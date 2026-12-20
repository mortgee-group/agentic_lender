from fastapi import Depends, FastAPI, HTTPException
from fastapi.middleware.cors import CORSMiddleware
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
    version="0.1.0"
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


@app.get("/health")
def health_check():
    return {"status": "ok"}


@app.get("/auth/me")
def get_current_user(decoded_token: dict = Depends(verify_firebase_token)):
    return {
        "uid": decoded_token["uid"]
    }

@app.get("/users/me")
def get_my_profile(decoded_token: dict = Depends(verify_firebase_token)):
    uid = decoded_token["uid"]

    profile = get_user_profile(uid)

    if profile is None:
        raise HTTPException(
            status_code=404,
            detail="User profile not found"
        )

    return profile

@app.post("/users/me", status_code=201)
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


@app.get("/borrower/dashboard")
def borrower_dashboard(
    profile: UserProfile = Depends(require_role(UserRole.BORROWER))
):
    return {
        "message": "Borrower access granted",
        "uid": profile.uid,
        "role": profile.role,
    }


@app.get("/broker/dashboard")
def broker_dashboard(
    profile: UserProfile = Depends(require_role(UserRole.BROKER))
):
    return {
        "message": "Broker access granted",
        "uid": profile.uid,
        "role": profile.role,
    }


@app.get("/underwriter/dashboard")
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
    tags=["Property Valuations"],
    responses={
        401: {"description": "Missing or invalid Firebase authentication"},
        403: {"description": "Borrower role required"},
        422: {"description": "Invalid property details"},
        502: {"description": "Invalid response or error from AL-AI"},
        503: {"description": "Property valuation service unavailable"},
    },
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


@app.post("/applications", status_code=201)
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


@app.get("/applications", response_model=list[LoanApplicationResponse])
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


@app.post("/portfolio/stress-test")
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


@app.post("/applications/{application_id}/assess")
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


@app.post("/applications/{application_id}/underwrite")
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


@app.get("/applications/{application_id}/ai-decision")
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


@app.patch("/applications/{application_id}/decision")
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


@app.post("/applications/{application_id}/tokenize")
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
    tags=["Application Lifecycle"],
    responses={409: {"description": "Funding prerequisites not satisfied"}},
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
    tags=["Application Lifecycle"],
    responses={409: {"description": "Closure prerequisites not satisfied"}},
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
    tags=["Audit"],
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
