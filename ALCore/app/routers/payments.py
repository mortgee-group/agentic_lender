"""Authenticated appraisal checkout and payment status routes."""

from typing import Annotated

from fastapi import APIRouter, Depends, HTTPException, Path, Response
from google.api_core.exceptions import GoogleAPICallError

from app.models import AppraisalPaymentResponse, AppraisalCheckoutResponse, UserProfile, UserRole
from app.payments import start_payment, verify_payment, get_payment_status
from app.permissions import require_role


router = APIRouter(tags=["Appraisal Payments"])
ApplicationId = Annotated[str, Path(min_length=1, max_length=128, pattern=r"^[A-Za-z0-9_-]+$")]


@router.post("/applications/{application_id}/appraisal-payment",
             response_model=AppraisalCheckoutResponse, response_model_exclude_none=True)
def initiate_appraisal_payment(
    application_id: ApplicationId,
    response: Response,
    profile: UserProfile = Depends(require_role(UserRole.BORROWER)),
):
    """Create or resume a single sandbox PaymentIntent for the owned application."""
    response.headers["Cache-Control"] = "no-store"
    try:
        return start_payment(application_id, profile.uid)
    except GoogleAPICallError:
        raise HTTPException(503, "Payment storage is currently unavailable") from None


@router.post("/applications/{application_id}/appraisal-payment/verify",
             response_model=AppraisalPaymentResponse)
def confirm_appraisal_payment(
    application_id: ApplicationId,
    profile: UserProfile = Depends(require_role(UserRole.BORROWER)),
):
    """Check the stored intent directly with Stripe; no client-supplied status."""
    try:
        return verify_payment(application_id, profile.uid)
    except GoogleAPICallError:
        raise HTTPException(503, "Payment storage is currently unavailable") from None


@router.get("/applications/{application_id}/appraisal-payment",
            response_model=AppraisalPaymentResponse)
def read_appraisal_payment(
    application_id: ApplicationId,
    profile: UserProfile = Depends(require_role(UserRole.BORROWER, UserRole.BROKER, UserRole.UNDERWRITER)),
):
    """Read the status visible to the owner, assigned broker or underwriter."""
    try:
        return get_payment_status(application_id, profile.uid, profile.role)
    except GoogleAPICallError:
        raise HTTPException(503, "Payment storage is currently unavailable") from None
