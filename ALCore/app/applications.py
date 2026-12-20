from datetime import datetime, timezone
from decimal import Decimal
from pydantic import ValidationError
from collections import Counter
from fastapi import HTTPException
from google.cloud import firestore
from google.cloud.firestore_v1 import FieldFilter
from app.firebase import db
from app.collateral import assessment_metrics, collateral_projection
from app.payments import require_paid_appraisal
from app.models import (
    LoanApplication,
    LoanApplicationCreate,
    LoanApplicationResponse,
    UnderwriterDecision,
    ApplicationStatus,
    TokenizationStatus,
    MORTGAGE_APR_BASIS_POINTS,
)


def create_application(
    borrower_id: str,
    application_data: LoanApplicationCreate,
) -> str:
    """Create a mortgage application in Firestore."""

    now = datetime.now(timezone.utc)

    # Calculate requested loan amount and estimated LTV.
    requested_loan_amount = (
        application_data.sellerAskingPrice - application_data.deposit
    )

    estimated_ltv = (
        requested_loan_amount / application_data.sellerAskingPrice
    ) * 100

    broker_id = select_least_busy_broker()

    application = LoanApplication(
        **application_data.model_dump(),
        borrowerId=borrower_id,
        brokerId=broker_id,
        requestedLoanAmount=requested_loan_amount,
        estimatedLTV=round(estimated_ltv, 2),
        createdAt=now,
        updatedAt=now,
        submittedAt=now,
    )


    document = db.collection("applications").document()
    document.set(application.model_dump())

    return document.id


def get_application(application_id: str) -> LoanApplicationResponse | None:
    """Retrieve a mortgage application with its Firestore document ID."""
    document = db.collection("applications").document(application_id).get()

    if not document.exists:
        return None

    return LoanApplicationResponse(
        **document.to_dict(),
        applicationId=document.id,
    )


def list_applications_for_user(
    uid: str,
    role: str,
) -> list[LoanApplicationResponse]:
    """Retrieve applications based on the user's role."""

    collection = db.collection("applications")

    if role == "borrower":
        documents = collection.where(
            "borrowerId", "==", uid
        ).stream()

    elif role == "broker":
        documents = collection.where(
            "brokerId", "==", uid
        ).stream()

    elif role == "underwriter":
        documents = collection.stream()

    else:
        return []

    applications = []

    for document in documents:
        try:
            application = LoanApplicationResponse(
                **document.to_dict(),
                applicationId=document.id,
            )
            applications.append(application)
        except ValidationError:
            # Older Firestore records may not match the current schema.
            continue

    return applications


def save_ai_decision(
    application_id: str,
    decision_data: dict,
) -> str:
    """
    Save an AI underwriting decision and update the application
    in a single Firestore transaction.

    The application must still be in the APPLIED state when
    persistence occurs. This prevents concurrent underwriting
    requests from creating multiple final AI decisions.
    """

    now = datetime.now(timezone.utc)

    decision_ref = db.collection("aiDecisions").document()

    application_ref = (
        db.collection("applications")
        .document(application_id)
    )

    transaction = db.transaction()

    decision_record = {
        "applicationId": application_id,
        "finalLendingDecision": decision_data["decision"],
        "creditMemorandum": decision_data.get("credit_memo"),
        "reasoningLogs": decision_data.get("agent_trails", []),
        "agentConsensus": decision_data.get("agent_outputs", {}),
        "individualDecisionTrails": decision_data.get(
            "agent_trails", []
        ),
        "createdAt": now,

        # Preserve the original AL-AI response for audit verification.
        "aiResponse": decision_data,
    }

    application_updates = {
        "estimatedLTV": decision_data.get("estimatedLTV"),
        "DTI": decision_data.get("DTI"),
        "approvalLikelihood": decision_data.get(
            "approvalLikelihood"
        ),
        "riskTier": decision_data.get("riskTier"),
        "lifecycleStatus": "AI_DELIBERATED",
        "updatedAt": now,

        # Identify the exact AI decision persisted for this application.
        "aiDecisionId": decision_ref.id,
    }

    @firestore.transactional
    def persist_decision(transaction):
        # Recheck the current application state inside the transaction.
        snapshot = application_ref.get(
            transaction=transaction
        )

        if not snapshot.exists:
            raise HTTPException(
                status_code=404,
                detail="Application not found",
            )

        application = snapshot.to_dict()

        if application.get("lifecycleStatus") != "APPLIED":
            raise HTTPException(
                status_code=409,
                detail=(
                    "AI underwriting has already been completed "
                    "or is no longer allowed"
                ),
            )

        # Persist the decision and lifecycle transition atomically.
        transaction.set(
            decision_ref,
            decision_record,
        )

        transaction.update(
            application_ref,
            application_updates,
        )

        return decision_ref.id

    return persist_decision(transaction)


def get_ai_decision(application_id: str) -> dict | None:
    """Retrieve the saved AI underwriting result for an application."""

    # Find the AI decision associated with this application.
    decision_docs = (
        db.collection("aiDecisions")
        .where(
            filter=FieldFilter("applicationId", "==", application_id)
        )
        .limit(1)
        .stream()
    )

    # Return the original AL-AI response, matching the POST endpoint.
    for document in decision_docs:
        return document.to_dict().get("aiResponse")

    # No saved decision exists for this application.
    return None


def save_valuation(
    application_id: str,
    property_data: dict,
    assessment_data: dict,
) -> str:
    """
    Save a property valuation and its application reference
    in a single Firestore transaction.

    Valuations can only be added while the mortgage application
    remains in the APPLIED lifecycle state.

    Once AI underwriting has completed, valuation evidence
    becomes historical lending evidence.
    """

    now = datetime.now(timezone.utc)

    valuation_ref = db.collection("valuations").document()

    application_ref = (
        db.collection("applications")
        .document(application_id)
    )

    transaction = db.transaction()

    valuation_record = {
        "applicationId": application_id,
        "valuationPrediction": assessment_data["predicted_value"],
        "valuationData": property_data,
        "assessmentMetrics": assessment_metrics(assessment_data),
        "createdAt": now,
    }

    @firestore.transactional
    def persist_valuation(transaction):
        # Revalidate the application lifecycle immediately before
        # saving the valuation.
        snapshot = application_ref.get(
            transaction=transaction
        )

        if not snapshot.exists:
            raise HTTPException(
                status_code=404,
                detail="Application not found",
            )

        application = snapshot.to_dict()

        if application.get("lifecycleStatus") != "APPLIED":
            raise HTTPException(
                status_code=409,
                detail=(
                    "Property assessment is no longer allowed "
                    "for this application"
                ),
            )

        require_paid_appraisal(application)

        # Save the valuation without modifying historical documents.
        transaction.set(
            valuation_ref,
            valuation_record,
        )

        # Record the most recently accepted valuation.
        transaction.update(
            application_ref,
            {
                "valuationId": valuation_ref.id,
                "updatedAt": now,
            },
        )

        return valuation_ref.id

    return persist_valuation(transaction)


def get_collateral_assessment(
    application_id: str, valuation_id: str | None,
) -> dict | None:
    """Read only the exact valuation referenced by the authorised application."""
    if not valuation_id or "/" in valuation_id or valuation_id in (".", ".."):
        return None
    snapshot = db.collection("valuations").document(valuation_id).get()
    if not snapshot.exists:
        return None
    valuation = snapshot.to_dict()
    if not valuation or valuation.get("applicationId") != application_id:
        return None
    return collateral_projection(application_id, valuation_id, valuation)


def get_valuation(application_id: str) -> dict | None:
    """Retrieve the saved property valuation for an application."""
    valuation_docs = (
        db.collection("valuations")
        .where(
            filter=FieldFilter("applicationId", "==", application_id)
        )
        .limit(1)
        .stream()
    )

    for document in valuation_docs:
        return document.to_dict()

    return None


def save_underwriter_decision(
    application_id: str,
    underwriter_id: str,
    decision: UnderwriterDecision,
) -> dict:
    """Save a final Underwriter decision atomically."""

    application_ref = db.collection("applications").document(application_id)
    transaction = db.transaction()

    @firestore.transactional
    def update_decision(transaction):
        snapshot = application_ref.get(transaction=transaction)

        if not snapshot.exists:
            raise HTTPException(
                status_code=404,
                detail="Application not found",
            )

        application = snapshot.to_dict()

        if application.get("lifecycleStatus") != "AI_DELIBERATED":
            raise HTTPException(
                status_code=409,
                detail="Only AI-deliberated applications can receive an Underwriter decision",
            )

        now = datetime.now(timezone.utc)

        new_status = (
            "UNDERWRITER_APPROVED"
            if decision == UnderwriterDecision.APPROVED
            else "CLOSED"
        )

        updates = {
            "underwriterDecision": decision.value,
            "decidedBy": underwriter_id,
            "decidedAt": now,
            "lifecycleStatus": new_status,
            "updatedAt": now,
        }

        if decision == UnderwriterDecision.APPROVED:
            approved_amount = application.get("requestedLoanAmount")

            if approved_amount is None or approved_amount <= 0:
                raise HTTPException(
                    status_code=409,
                    detail="Cannot approve an application without a valid loan amount",
                )

            updates["approvedLoanAmount"] = approved_amount
            updates["approvedAprBasisPoints"] = MORTGAGE_APR_BASIS_POINTS
            updates["interestRateConfirmed"] = True
        transaction.update(application_ref, updates)

        return {
            "applicationId": application_id,
            "underwriterDecision": decision.value,
            "lifecycleStatus": new_status,
            "decidedBy": underwriter_id,
            "decidedAt": now,
        }

    return update_decision(transaction)

def fund_application(application_id: str, underwriter_id: str) -> dict:
    """Record simulated disbursement after confirmed loan tokenization."""

    application_ref = db.collection("applications").document(application_id)
    token_ref = db.collection("loanTokenizations").document(application_id)
    transaction = db.transaction()

    @firestore.transactional
    def persist_funding(transaction):
        snapshot = application_ref.get(transaction=transaction)
        if not snapshot.exists:
            raise HTTPException(status_code=404, detail="Application not found")

        application = snapshot.to_dict()
        if (
            application.get("lifecycleStatus") != ApplicationStatus.UNDERWRITER_APPROVED
            or application.get("underwriterDecision") != UnderwriterDecision.APPROVED
            or application.get("fundedAt") is not None
            or application.get("fundedAmount") is not None
            or application.get("fundedBy") is not None
            or application.get("fundingMode") is not None
        ):
            raise HTTPException(
                status_code=409,
                detail="Only unfunded, underwriter-approved applications can be funded",
            )

        amount = application.get("approvedLoanAmount")
        if type(amount) not in (int, float):
            raise HTTPException(status_code=409, detail="Invalid approved loan amount")
        decimal_amount = Decimal(str(amount))
        if not decimal_amount.is_finite() or decimal_amount <= 0:
            raise HTTPException(status_code=409, detail="Invalid approved loan amount")
        principal_cents = decimal_amount * 100
        if principal_cents != principal_cents.to_integral_value():
            raise HTTPException(status_code=409, detail="Invalid approved loan amount")

        # Read both documents within the transaction, before writing.
        token_snapshot = token_ref.get(transaction=transaction)
        token = token_snapshot.to_dict() if token_snapshot.exists else None
        if (
            not token
            or token.get("applicationId") != application_id
            or token.get("status") != TokenizationStatus.COMPLETED
            or type(token.get("tokenId")) is not int
            or token["tokenId"] < 0
            or type(token.get("chainId")) is not int
            or token["chainId"] <= 0
            or any(
                not isinstance(token.get(key), str) or not token[key].strip()
                for key in ("transactionHash", "contractAddress", "auditHash")
            )
        ):
            raise HTTPException(
                status_code=409,
                detail="Confirmed loan tokenization is required before funding",
            )

        # Current tokenizations preserve the original principal commitment.
        # Legacy completed records may not contain this commitment.
        commitment = token.get("tokenCommitment")
        if commitment is not None or token.get("auditEvidenceVersion") is not None:
            if (
                not isinstance(commitment, dict)
                or type(commitment.get("principalCents")) is not int
                or commitment["principalCents"] != principal_cents
            ):
                raise HTTPException(
                    status_code=409,
                    detail="Approved amount does not match the tokenized principal",
                )

        now = datetime.now(timezone.utc)
        updates = {
            "lifecycleStatus": ApplicationStatus.FUNDED.value,
            "fundedAmount": amount,
            "fundedAt": now,
            "fundedBy": underwriter_id,
            "fundingMode": "SIMULATED",
            "updatedAt": now,
        }
        transaction.update(application_ref, updates)
        return {"applicationId": application_id, **updates}

    return persist_funding(transaction)


def close_funded_application(application_id: str, underwriter_id: str) -> dict:
    """Record simulated settlement of a funded mortgage."""

    application_ref = db.collection("applications").document(application_id)
    transaction = db.transaction()

    @firestore.transactional
    def persist_closure(transaction):
        snapshot = application_ref.get(transaction=transaction)
        if not snapshot.exists:
            raise HTTPException(status_code=404, detail="Application not found")

        application = snapshot.to_dict()
        if (
            application.get("lifecycleStatus") != ApplicationStatus.FUNDED
            or application.get("underwriterDecision") != UnderwriterDecision.APPROVED
            or application.get("fundingMode") != "SIMULATED"
            or application.get("fundedAt") is None
            or application.get("closedAt") is not None
        ):
            raise HTTPException(
                status_code=409,
                detail="Only funded, approved applications can be closed by settlement",
            )

        now = datetime.now(timezone.utc)
        updates = {
            "lifecycleStatus": ApplicationStatus.CLOSED.value,
            "closedAt": now,
            "closedBy": underwriter_id,
            "closureReason": "SIMULATED_SETTLEMENT",
            "updatedAt": now,
        }
        transaction.update(application_ref, updates)
        return {"applicationId": application_id, **updates}

    return persist_closure(transaction)


def select_least_busy_broker() -> str:
    """Return the UID of the broker with the fewest active applications."""

    brokers = list(
        db.collection("users")
        .where(filter=FieldFilter("role", "==", "broker"))
        .stream()
    )

    if not brokers:
        raise HTTPException(
            status_code=503,
            detail="No brokers are currently available",
        )

    counts = Counter()

    for application in db.collection("applications").stream():
        application_data = application.to_dict()

        broker_id = application_data.get("brokerId")
        lifecycle_status = application_data.get("lifecycleStatus")

        if broker_id and lifecycle_status != "CLOSED":
            counts[broker_id] += 1

    return min(
        (broker.id for broker in brokers),
        key=lambda uid: (counts[uid], uid),
    )


def has_valuation(application_id: str) -> bool:
    """Check whether an AI valuation exists for an application."""
    valuation_docs = (
        db.collection("valuations")
        .where(
            filter=FieldFilter("applicationId", "==", application_id)
        )
        .limit(1)
        .stream()
    )

    return any(valuation_docs)
