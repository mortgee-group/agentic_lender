from fastapi import Depends, FastAPI, HTTPException
from fastapi.middleware.cors import CORSMiddleware
from app.api_docs import (
    API_DESCRIPTION, OPENAPI_TAGS, SWAGGER_UI_PARAMETERS,
    documented_errors, request_examples, response_example,
)
from app.auth import verify_firebase_token
from app.users import get_user_profile, create_user_profile
from app.permissions import require_role
from app.audit import verify_application_audit
from app.staff_invitations import resolve_registration_role
from google.api_core.exceptions import AlreadyExists
import httpx
import logging
from datetime import datetime, timezone
from pydantic import ValidationError
from app.ai_client import (
    assess_application,
    underwrite_application,
    predict_property_value,
    stress_test_portfolio,
)
from app.portfolio_stress import PortfolioStressRequest, run_portfolio_scenario
from app.tokenization import (
    tokenize_approved_application,
    get_existing_tokenization,
)
from app.routers.messaging import router as messaging_router
from app.routers.feedback import router as feedback_router
from app.routers.payments import router as payments_router
from app.payments import require_paid_appraisal
from app.applications import (
    create_application,
    get_application,
    get_ai_decision,
    get_collateral_assessment,
    has_valuation,
    list_applications_for_user,
    save_ai_decision,
    save_valuation,
    save_underwriter_decision,
    fund_application,
    close_funded_application,
)
from app.models import (
    UserProfile,
    UserProfileCreate,
    UserRole,
    LoanApplicationCreate,
    LoanApplicationResponse,
    UnderwriterDecisionRequest,
    ApplicationStatus,
    TokenizationResponse,
    AuditVerificationResponse,
    PropertyValuationRequest,
    PropertyValuationResponse,
    FundingResponse,
    CollateralAssessmentResponse,
    ClosureResponse,
)
logger = logging.getLogger(__name__)
app = FastAPI(
    title="Agentic Lender Core API",
    version="0.1.0",
    description=API_DESCRIPTION,
    openapi_tags=OPENAPI_TAGS,
    swagger_ui_parameters=SWAGGER_UI_PARAMETERS,
)

# Allow local React development and the approved Firebase Hosting staging site.
app.add_middleware(
    CORSMiddleware,
    allow_origins=[
        "http://localhost:5173",
        "http://127.0.0.1:5173",
        "https://agentic-lender-8ad70.web.app",
    ],
    allow_credentials=False,
    allow_methods=["GET", "POST", "PATCH"],
    allow_headers=["*"],
)


# Register application-related messaging endpoints.
app.include_router(messaging_router)
app.include_router(feedback_router)
app.include_router(payments_router)


@app.get(
    "/health",
    tags=['System'],
    summary='Check API health',
    description=(
        'Public endpoint. Confirms the API is running, not Firebase, AL-AI, Stripe or blockchain '
        'availability.'
    ),
    responses={200: response_example('API is running.', {'status': 'ok'})},
)
def health_check():
    return {"status": "ok"}


@app.get(
    "/auth/me",
    tags=['Identity & Access'],
    summary='Verify Firebase identity',
    description=(
        '**Access:** authenticated Firebase user. Returns the UID from the verified token; a '
        'registered Firestore profile is not required.'
    ),
    responses={
        **documented_errors(401),
        200: response_example('Verified Firebase identity.', {'uid': 'synthetic-user-id'}),
    },
)
def get_current_user(decoded_token: dict = Depends(verify_firebase_token)):
    return {
        "uid": decoded_token["uid"]
    }

@app.get(
    "/users/me",
    tags=['Identity & Access'],
    summary='Read my profile',
    description=(
        '**Access:** authenticated Firebase user. Retrieves the registered Firestore profile for '
        'the token UID.'
    ),
    responses=documented_errors(
        401,
        404,
        descriptions={404: 'No profile has been registered for this identity.'},
    ),
)
def get_my_profile(decoded_token: dict = Depends(verify_firebase_token)):
    uid = decoded_token["uid"]

    profile = get_user_profile(uid)

    if profile is None:
        raise HTTPException(
            status_code=404,
            detail="User profile not found"
        )

    return profile

@app.post(
    "/users/me",
    status_code=201,
    tags=['Identity & Access'],
    summary='Register my profile',
    description=(
        '**Access:** authenticated Firebase user. UID and email come from the token. Borrowers '
        'need no invitation; staff registration requires the matching demonstration invitation. '
        'Existing profiles cannot be overwritten.'
    ),
    responses=documented_errors(
        400,
        401,
        403,
        409,
        descriptions={
            400: 'Firebase account has no email address.',
            403: 'Missing, invalid or mismatched invitation.',
            409: 'A profile already exists for this UID.',
        },
    ),
    openapi_extra=request_examples(
        {
            'borrower': {
                'summary': 'Borrower registration',
                'value': {'first_name': 'Demo', 'last_name': 'Borrower', 'role': 'borrower'},
            },
            'staff': {
                'summary': 'Staff registration (replace invitation placeholder)',
                'value': {
                    'first_name': 'Demo',
                    'last_name': 'Broker',
                    'role': 'broker',
                    'invitation_code': '<staff invitation>',
                },
            },
        },
    ),
)
def register_user(
    data: UserProfileCreate,
    decoded_token: dict = Depends(verify_firebase_token)
):
    uid = decoded_token["uid"]
    email = decoded_token.get("email")

    if not email:
        raise HTTPException(
            status_code=400,
            detail="Firebase account has no email address"
        )

    # Staff roles require a valid server-controlled invitation.
    registration_role = resolve_registration_role(
        requested_role=data.role,
        invitation_code=data.invitation_code,
    )

    now = datetime.now(timezone.utc)

    profile = UserProfile(
        uid=uid,
        email=email,
        role=registration_role,
        display_name=f"{data.first_name} {data.last_name}",
        first_name=data.first_name,
        last_name=data.last_name,
        phone_number=data.phone_number,
        createdAt=now,
        updatedAt=now,
    )

    try:
        return create_user_profile(profile)
    except AlreadyExists:
        raise HTTPException(
            status_code=409,
            detail="User profile already exists"
        )


@app.get(
    "/borrower/dashboard",
    tags=['Identity & Access'],
    summary='Check borrower access',
    description=(
        '**Access:** borrower only. Confirms role access; does not return a dashboard data set.'
    ),
    responses=documented_errors(401, 403),
)
def borrower_dashboard(
    profile: UserProfile = Depends(require_role(UserRole.BORROWER))
):
    return {
        "message": "Borrower access granted",
        "uid": profile.uid,
        "role": profile.role,
    }


@app.get(
    "/broker/dashboard",
    tags=['Identity & Access'],
    summary='Check broker access',
    description=(
        '**Access:** broker only. Confirms role access; does not return a dashboard data set.'
    ),
    responses=documented_errors(401, 403),
)
def broker_dashboard(
    profile: UserProfile = Depends(require_role(UserRole.BROKER))
):
    return {
        "message": "Broker access granted",
        "uid": profile.uid,
        "role": profile.role,
    }


@app.get(
    "/underwriter/dashboard",
    tags=['Identity & Access'],
    summary='Check underwriter access',
    description=(
        '**Access:** underwriter only. Confirms role access; does not return a dashboard data '
        'set.'
    ),
    responses=documented_errors(401, 403),
)
def underwriter_dashboard(
    profile: UserProfile = Depends(require_role(UserRole.UNDERWRITER))
):
    return {
        "message": "Underwriter access granted",
        "uid": profile.uid,
        "role": profile.role,
    }


@app.post(
    "/property-valuations",
    response_model=PropertyValuationResponse,
    tags=['Property Valuations'],
    summary='Estimate property price',
    description=(
        "**Access:** borrower only. Returns an EUR estimate from AL-AI's Random Forest model. No "
        'application, appraisal fee, lending decision or persisted valuation is involved.'
    ),
    responses=documented_errors(
        401,
        403,
        502,
        503,
        descriptions={
            502: 'AL-AI returned an error or invalid prediction.',
            503: 'AL-AI cannot be reached.',
        },
    ),
    openapi_extra=request_examples(
        {
            'property': {
                'summary': 'Synthetic property',
                'value': {
                    'county': 'Kilkenny',
                    'floor_area': 115,
                    'bedrooms': 3,
                    'bathrooms': 2,
                    'year_built': 2010,
                    'property_type': 'SEMI_DETACHED',
                    'ber_rating': 'B2',
                },
            },
        },
    ),
)
async def estimate_property_value(
    data: PropertyValuationRequest,
    profile: UserProfile = Depends(
        require_role(UserRole.BORROWER)
    ),
) -> PropertyValuationResponse:
    """
    Return a standalone property price estimate for a signed-in borrower.

    Reuses AL-AI's Random Forest model without creating a mortgage
    application, persisting valuation evidence or invoking underwriting.
    """

    try:
        # Forward only validated property characteristics.
        prediction = await predict_property_value(
            data.model_dump(mode="json")
        )

        # Validate upstream data before returning it to Android.
        return PropertyValuationResponse.model_validate(
            prediction
        )

    except httpx.RequestError:
        raise HTTPException(
            status_code=503,
            detail="Property valuation service is currently unavailable",
        )

    except httpx.HTTPStatusError:
        raise HTTPException(
            status_code=502,
            detail="Property valuation service returned an error",
        )

    except (ValidationError, ValueError):
        raise HTTPException(
            status_code=502,
            detail="Property valuation service returned an invalid response",
        )


@app.post(
    "/applications",
    status_code=201,
    tags=['Mortgage Applications'],
    summary='Submit mortgage application',
    description=(
        '**Access:** borrower only. Creates an APPLIED application, derives the borrower '
        'identity, calculates the initial requested loan amount and LTV, and automatically '
        'assigns the least-busy broker. Payment is a separate step.'
    ),
    responses={
        **documented_errors(
            401,
            403,
            503,
            descriptions={503: 'No broker is currently available.'},
        ),
        201: response_example(
            'Application created.',
            {
                'applicationId': 'synthetic-application-id',
                'message': 'Mortgage application created successfully',
            },
        ),
    },
    openapi_extra=request_examples(
        {
            'application': {
                'summary': 'Synthetic mortgage application',
                'value': {
                    'householdAnnualGrossIncome': 75000,
                    'existingDebtLiabilities': 10000,
                    'deposit': 70000,
                    'requestedMortgageTerm': 30,
                    'sellerAskingPrice': 350000,
                    'property': {
                        'county': 'Kilkenny',
                        'floor_area': 115,
                        'bedrooms': 3,
                        'bathrooms': 2,
                        'year_built': 2010,
                        'property_type': 'SEMI_DETACHED',
                        'ber_rating': 'B2',
                    },
                },
            },
        },
    ),
)
def submit_application(
    data: LoanApplicationCreate,
    profile: UserProfile = Depends(require_role(UserRole.BORROWER)),
):
    application_id = create_application(
        borrower_id=profile.uid,
        application_data=data,
    )

    return {
        "applicationId": application_id,
        "message": "Mortgage application created successfully",
    }


def get_authorized_application(
    application_id: str,
    profile: UserProfile,
) -> LoanApplicationResponse:
    """Retrieve an application and enforce application-level access."""

    application = get_application(application_id)

    if application is None:
        raise HTTPException(
            status_code=404,
            detail="Application not found",
        )

    if profile.role == UserRole.BORROWER:
        if application.borrowerId != profile.uid:
            raise HTTPException(
                status_code=403,
                detail="Insufficient permissions",
            )

    elif profile.role == UserRole.BROKER:
        if application.brokerId != profile.uid:
            raise HTTPException(
                status_code=403,
                detail="Insufficient permissions",
            )

    elif profile.role != UserRole.UNDERWRITER:
        raise HTTPException(
            status_code=403,
            detail="Insufficient permissions",
        )

    return application


@app.get(
    "/applications/{application_id}",
    response_model=LoanApplicationResponse,
    tags=['Mortgage Applications'],
    summary='Read application',
    description=(
        '**Access:** borrower (own application), assigned broker, or underwriter. Returns the '
        'saved application and its current status, using the Firestore document ID.'
    ),
    responses=documented_errors(401, 403, 404),
)
def retrieve_application(
    application_id: str,
    profile: UserProfile = Depends(
        require_role(
            UserRole.BORROWER,
            UserRole.BROKER,
            UserRole.UNDERWRITER,
        )
    ),
):
    """Retrieve an authorized mortgage application."""

    return get_authorized_application(application_id, profile)


@app.get(
    "/applications",
    response_model=list[LoanApplicationResponse],
    tags=['Mortgage Applications'],
    summary='List authorised applications',
    description=(
        '**Access:** borrower (own application), assigned broker, or underwriter. Lists only '
        'records visible to the caller, including lifecycle and available payment or lending '
        'metadata. Historical schema-invalid records may be omitted.'
    ),
    responses=documented_errors(401, 403),
)
def list_applications(
    profile: UserProfile = Depends(
        require_role(
            UserRole.BORROWER,
            UserRole.BROKER,
            UserRole.UNDERWRITER,
        )
    ),
):
    return list_applications_for_user(
        uid=profile.uid,
        role=profile.role.value,
    )


@app.get(
    "/applications/{application_id}/collateral-assessment",
    response_model=CollateralAssessmentResponse,
    tags=['Assessment & Collateral'],
    summary='Read saved collateral assessment',
    description=(
        '**Access:** assigned broker or underwriter. Read-only. Returns the exact valuation '
        'referenced by the application, including saved numeric metrics when available. Does not '
        'rerun AI; historical missing metrics remain unavailable.'
    ),
    responses=documented_errors(
        401,
        403,
        404,
        descriptions={404: 'Application or referenced collateral assessment not found.'},
    ),
)
def retrieve_collateral_assessment(
    application_id: str,
    profile: UserProfile = Depends(
        require_role(UserRole.BROKER, UserRole.UNDERWRITER)
    ),
):
    """Return saved collateral evidence without rerunning assessment or AI."""
    application = get_authorized_application(application_id, profile)
    evidence = get_collateral_assessment(application_id, application.valuationId)
    if evidence is None:
        raise HTTPException(
            status_code=404, detail="Saved collateral assessment not found"
        )
    return evidence


@app.post(
    "/portfolio/stress-test",
    tags=['Portfolio Stress Testing'],
    summary='Simulate portfolio stress',
    description=(
        '**Access:** underwriter only. Applies interest-rate and property-price shocks to active '
        'eligible Firestore applications through AL-AI. Returns scenario results and skipped '
        'records without changing applications or audit evidence.'
    ),
    responses=documented_errors(401, 403, 502, 503),
    openapi_extra=request_examples(
        {
            'scenario': {
                'summary': 'Rate rise and property downturn',
                'value': {
                    'current_rate_pct': 3.75,
                    'rate_shock_bps': 200,
                    'property_drop_pct': 10,
                },
            },
        },
    ),
)
async def portfolio_stress_test(
    scenario: PortfolioStressRequest,
    profile: UserProfile = Depends(require_role(UserRole.UNDERWRITER)),
):
    """Simulate all active authorised applications; no database mutations."""
    applications = list_applications_for_user(uid=profile.uid, role=profile.role.value)
    try:
        return await run_portfolio_scenario(applications, scenario, stress_test_portfolio)
    except httpx.RequestError:
        raise HTTPException(status_code=503, detail="AI stress testing service is currently unavailable")
    except (httpx.HTTPStatusError, ValueError):
        raise HTTPException(status_code=502, detail="AI stress testing service returned an invalid response")


@app.post(
    "/applications/{application_id}/assess",
    tags=['Assessment & Collateral'],
    summary='Run property and affordability assessment',
    description=(
        '**Access:** assigned broker or underwriter. Requires lifecycle APPLIED and a verified '
        'appraisal fee (PAID). No request body. Reads property and financial inputs from '
        'Firestore, calls AL-AI and persists valuation evidence. Lifecycle remains APPLIED. '
        'Reassessment is prohibited after underwriting.'
    ),
    responses={
        **documented_errors(
            401,
            403,
            404,
            409,
            502,
            503,
            descriptions={
                409: 'Appraisal fee payment is required, or assessment is no longer allowed.',
                502: 'AL-AI assessment returned an error.',
                503: 'AL-AI assessment service is unavailable.',
            },
        ),
        200: response_example(
            'Assessment returned and valuation evidence saved.',
            {
                'predicted_value': 340000,
                'overvaluation_pct': 2.94,
                'ltv': 82.35,
                'dti': 30.0,
                'stress_tested_repayment': 1700,
                'max_borrowing_capacity': 262500,
            },
        ),
    },
)
async def assess_mortgage_application(
    application_id: str,
    profile: UserProfile = Depends(
        require_role(
            UserRole.BROKER,
            UserRole.UNDERWRITER,
        )
    ),
):
    """
    Request an AI property assessment for an active mortgage
    application and persist the valuation evidence.
    """

    application = get_application(application_id)

    if application is None:
        raise HTTPException(
            status_code=404,
            detail="Application not found",
        )

    # Brokers may only assess applications assigned to them.
    if (
        profile.role == UserRole.BROKER
        and application.brokerId != profile.uid
    ):
        raise HTTPException(
            status_code=403,
            detail="Insufficient permissions",
        )

    # Historical lending evidence must not be replaced after
    # AI underwriting has completed.
    if application.lifecycleStatus != ApplicationStatus.APPLIED:
        raise HTTPException(
            status_code=409,
            detail=(
                "Property assessment is no longer allowed "
                "for this application"
            ),
        )

    require_paid_appraisal(application)

    # Send only the required mortgage information to AL-AI.
    assessment_data = application.model_dump(
        mode="json",
        include={
            "householdAnnualGrossIncome",
            "existingDebtLiabilities",
            "deposit",
            "requestedMortgageTerm",
            "sellerAskingPrice",
            "property",
        },
    )

    try:
        assessment = await assess_application(
            assessment_data
        )

    except httpx.RequestError:
        raise HTTPException(
            status_code=503,
            detail=(
                "AI assessment service is currently unavailable"
            ),
        )

    except httpx.HTTPStatusError:
        raise HTTPException(
            status_code=502,
            detail="AI assessment service returned an error",
        )

    # The persistence layer rechecks the lifecycle inside a
    # Firestore transaction in case underwriting completed
    # while AL-AI was processing the assessment.
    save_valuation(
        application_id,
        assessment_data["property"],
        assessment,
    )

    return assessment


@app.post(
    "/applications/{application_id}/underwrite",
    tags=['Underwriting & Decisions'],
    summary='Run AI underwriting',
    description=(
        '**Access:** underwriter only. Requires APPLIED and a saved assessment. No request body. '
        'Runs the AI committee, persists the decision and reasoning, and transitions to '
        'AI_DELIBERATED. Does not constitute human approval or mint a loan token.'
    ),
    responses=documented_errors(
        401,
        403,
        404,
        409,
        502,
        503,
        descriptions={409: 'Assessment missing or underwriting is no longer permitted.'},
    ),
)
async def underwrite_mortgage_application(
    application_id: str,
    profile: UserProfile = Depends(require_role(UserRole.UNDERWRITER)),
):
    application = get_application(application_id)

    if application is None:
        raise HTTPException(
            status_code=404,
            detail="Application not found",
        )
    if application.lifecycleStatus != ApplicationStatus.APPLIED:
        raise HTTPException(
            status_code=409,
            detail="AI underwriting has already been completed or is no longer allowed",
        )
    if not has_valuation(application_id):
        raise HTTPException(
            status_code=409,
            detail="AI assessment must be completed before underwriting",
        )

    underwriting_data = application.model_dump(
        mode="json",
        include={
            "borrowerId",
            "brokerId",
            "requestedLoanAmount",
            "householdAnnualGrossIncome",
            "existingDebtLiabilities",
            "deposit",
            "requestedMortgageTerm",
            "sellerAskingPrice",
            "property",
        },
    )

    underwriting_data["applicationId"] = application_id

    if not underwriting_data.get("requestedLoanAmount"):
        underwriting_data["requestedLoanAmount"] = (
            application.sellerAskingPrice - application.deposit
        )

    try:
        decision = await underwrite_application(underwriting_data)
    except httpx.RequestError:
        raise HTTPException(
            status_code=503,
            detail="AI underwriting service is currently unavailable",
        )
    except httpx.HTTPStatusError:
        raise HTTPException(
            status_code=502,
            detail="AI underwriting service returned an error",
        )

    save_ai_decision(application_id, decision)

    return decision


@app.get(
    "/applications/{application_id}/ai-decision",
    tags=['Underwriting & Decisions'],
    summary='Read saved AI decision',
    description=(
        '**Access:** underwriter only. Read-only retrieval of the credit memorandum, committee '
        'outputs and reasoning trails. Does not rerun AL-AI.'
    ),
    responses=documented_errors(
        401,
        403,
        404,
        descriptions={404: 'Application or saved AI decision not found.'},
    ),
)
def retrieve_ai_decision(
    application_id: str,
    profile: UserProfile = Depends(require_role(UserRole.UNDERWRITER)),
):
    """Retrieve a saved AI underwriting decision without rerunning AL-AI."""

    # Confirm the mortgage application exists.
    application = get_application(application_id)

    if application is None:
        raise HTTPException(
            status_code=404,
            detail="Application not found",
        )

    # Retrieve the AI result previously saved in Firestore.
    decision = get_ai_decision(application_id)

    if decision is None:
        raise HTTPException(
            status_code=404,
            detail="AI underwriting decision not found",
        )

    return decision


@app.patch(
    "/applications/{application_id}/decision",
    tags=['Underwriting & Decisions'],
    summary='Record human lending decision',
    description=(
        '**Access:** underwriter only. Requires AI_DELIBERATED and interest rate confirmation for '
        'approval. Approval persists '
        'UNDERWRITER_APPROVED then attempts tokenization; rejection closes the application '
        'without funding. An UNCONFIRMED tokenization result does not undo an approved decision.'
    ),
    responses=documented_errors(
        401,
        403,
        404,
        409,
        descriptions={409: 'Application is not eligible for a human decision.'},
    ),
    openapi_extra=request_examples(
        {
            'approve': {
                'summary': 'Approve',
                'value': {'decision': 'APPROVED', 'confirmInterestRate': True},
            },
            'reject': {'summary': 'Reject', 'value': {'decision': 'REJECTED'}},
        },
    ),
)
def decide_mortgage_application(
    application_id: str,
    data: UnderwriterDecisionRequest,
    profile: UserProfile = Depends(require_role(UserRole.UNDERWRITER)),
):
    """Record an Underwriter decision and tokenize approved mortgages."""

    # Persist the human decision before interacting with the blockchain.
    result = save_underwriter_decision(
        application_id=application_id,
        underwriter_id=profile.uid,
        decision=data.decision,
    )

    # Only approved mortgages can be tokenized.
    if result["lifecycleStatus"] != "UNDERWRITER_APPROVED":
        return result

    try:
        result["tokenization"] = tokenize_approved_application(
            application_id=application_id,
            underwriter_id=profile.uid,
        )

    except HTTPException as error:
        logger.warning(
            "Automatic tokenization unconfirmed for application %s: %s",
            application_id,
            error.detail,
        )

        result["tokenization"] = {
            "status": "UNCONFIRMED",
            "detail": error.detail,
        }

    except Exception:
        logger.exception(
            "Unexpected tokenization error for application %s",
            application_id,
        )

        result["tokenization"] = {
            "status": "UNCONFIRMED",
            "detail": "Automatic tokenization could not be confirmed",
        }

    return result


@app.post(
    "/applications/{application_id}/tokenize",
    tags=['Blockchain & Audit'],
    summary='Mint or recover mortgage loan note',
    description=(
        '**Access:** underwriter only. Requires a human-approved mortgage and valid lending '
        'evidence. Attempts tokenization using the configured development blockchain; retry can '
        'recover a previously submitted tokenization. Does not fund the mortgage.'
    ),
    responses=documented_errors(
        401,
        403,
        404,
        409,
        503,
        descriptions={
            409: 'Tokenization prerequisites or evidence are inconsistent.',
            503: 'Blockchain tokenization is unavailable.',
        },
    ),
)
def tokenize_mortgage_application(
    application_id: str,
    profile: UserProfile = Depends(require_role(UserRole.UNDERWRITER)),
):
    """Tokenize an approved mortgage on the local blockchain."""

    return tokenize_approved_application(
        application_id=application_id,
        underwriter_id=profile.uid,
    )


@app.post(
    "/applications/{application_id}/fund",
    response_model=FundingResponse,
    tags=['Application Lifecycle'],
    summary='Record simulated funding',
    description=(
        '**Access:** underwriter only. Requires approved application and COMPLETED tokenization. '
        'No request body. Records FUNDED and funding metadata; does not transfer money or perform '
        'a fresh on-chain audit.'
    ),
    responses=documented_errors(
        401,
        403,
        404,
        409,
        descriptions={409: 'Funding prerequisites not satisfied or already funded.'},
    ),
)
def fund_mortgage_application(
    application_id: str,
    profile: UserProfile = Depends(require_role(UserRole.UNDERWRITER)),
):
    """Record simulated funding of an approved, tokenized mortgage."""
    return fund_application(
        application_id=application_id,
        underwriter_id=profile.uid,
    )


@app.post(
    "/applications/{application_id}/close",
    response_model=ClosureResponse,
    tags=['Application Lifecycle'],
    summary='Record simulated settlement',
    description=(
        '**Access:** underwriter only. Requires a funded, approved application. No request body. '
        'Records CLOSED with settlement metadata; does not transfer money or change the loan '
        'token.'
    ),
    responses=documented_errors(
        401,
        403,
        404,
        409,
        descriptions={409: 'Closure prerequisites not satisfied or already closed.'},
    ),
)
def close_mortgage_application(
    application_id: str,
    profile: UserProfile = Depends(require_role(UserRole.UNDERWRITER)),
):
    """Record simulated settlement of a funded mortgage."""
    return close_funded_application(
        application_id=application_id,
        underwriter_id=profile.uid,
    )


@app.get(
    "/applications/{application_id}/tokenization",
    response_model=TokenizationResponse,
    response_model_exclude_none=True,
    tags=['Blockchain & Audit'],
    summary='Read tokenization record',
    description=(
        '**Access:** borrower (own application), assigned broker, or underwriter. Returns stored '
        'token ID, transaction hash, chain ID, contract address and audit metadata when '
        'available. A COMPLETED record does not establish that it is still verifiable on-chain.'
    ),
    responses=documented_errors(
        401,
        403,
        404,
        descriptions={404: 'Application or tokenization record not found.'},
    ),
)
def retrieve_tokenization(
    application_id: str,
    profile: UserProfile = Depends(
        require_role(
            UserRole.BORROWER,
            UserRole.BROKER,
            UserRole.UNDERWRITER,
        )
    ),
):
    """Retrieve a saved mortgage tokenization record."""

    # Verify application access before retrieving blockchain metadata.
    get_authorized_application(application_id, profile)

    record = get_existing_tokenization(application_id)

    if record is None:
        raise HTTPException(
            status_code=404,
            detail="Tokenization record not found",
        )

    return record


@app.get(
    "/applications/{application_id}/audit/verify",
    response_model=AuditVerificationResponse,
    tags=['Blockchain & Audit'],
    summary='Verify mortgage audit evidence',
    description=(
        '**Access:** borrower (own application), assigned broker, or underwriter. Read-only '
        'comparison of original Firestore evidence with token and transaction commitments. '
        'Inspect the returned status (VERIFIED, MISMATCH, UNAVAILABLE, NOT_TOKENIZED or PENDING); '
        'HTTP 200 alone does not mean verification succeeded.'
    ),
    responses=documented_errors(401, 403, 404),
)
def verify_mortgage_audit(
    application_id: str,
    profile: UserProfile = Depends(
        require_role(
            UserRole.BORROWER,
            UserRole.BROKER,
            UserRole.UNDERWRITER,
        )
    ),
):
    """Verify mortgage audit evidence against the blockchain."""

    # Application access must be verified before retrieving
    # private lending evidence or blockchain audit metadata.
    application = get_authorized_application(
        application_id,
        profile,
    )

    # Verification is read-only and never submits a transaction.
    return verify_application_audit(application)
