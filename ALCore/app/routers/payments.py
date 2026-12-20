"""Authenticated appraisal checkout and payment status routes."""

from typing import Annotated

from fastapi import APIRouter, Depends, HTTPException, Path, Response
from google.api_core.exceptions import GoogleAPICallError

from app.models import AppraisalPaymentResponse, AppraisalCheckoutResponse, UserProfile, UserRole
from app.payments import start_payment, verify_payment, get_payment_status
from app.api_docs import documented_errors
from app.permissions import require_role


router = APIRouter(tags=["Appraisal Payments"])
ApplicationId = Annotated[str, Path(min_length=1, max_length=128, pattern=r"^[A-Za-z0-9_-]+$")]


@router.post(
    "/applications/{application_id}/appraisal-payment",
    response_model=AppraisalCheckoutResponse,
    response_model_exclude_none=True,
    summary='Start or resume appraisal payment',
    description=(
        '**Access:** owning borrower only. Requires APPLIED for new checkout. No request body. '
        'Creates or reuses the sandbox PaymentIntent. A payable intent returns clientSecret and '
        'optionally the test publishable key. Already-paid or processing payments may return '
        'status without checkout details.'
    ),
    responses=documented_errors(
        401,
        403,
        404,
        409,
        502,
        503,
        descriptions={
            409: 'Application is not eligible, or payment state requires reconciliation.',
            503: 'Stripe sandbox or payment storage is unavailable or not configured.',
        },
    ),
)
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


@router.post(
    "/applications/{application_id}/appraisal-payment/verify",
    response_model=AppraisalPaymentResponse,
    summary='Verify appraisal payment with Stripe',
    description=(
        '**Access:** owning borrower only. No request body. Retrieves the bound PaymentIntent '
        'directly from Stripe. Only a matching successful sandbox payment is recorded PAID; a '
        'pending outcome does not unlock assessment. Safe to repeat.'
    ),
    responses=documented_errors(
        401,
        403,
        404,
        409,
        502,
        503,
        descriptions={409: 'Payment not started or Stripe details do not match the application.'},
    ),
)
def confirm_appraisal_payment(
    application_id: ApplicationId,
    profile: UserProfile = Depends(require_role(UserRole.BORROWER)),
):
    """Check the stored intent directly with Stripe; no client-supplied status."""
    try:
        return verify_payment(application_id, profile.uid)
    except GoogleAPICallError:
        raise HTTPException(503, "Payment storage is currently unavailable") from None


@router.get(
    "/applications/{application_id}/appraisal-payment",
    response_model=AppraisalPaymentResponse,
    summary='Read appraisal payment status',
    description=(
        '**Access:** borrower (own application), assigned broker, or underwriter. Returns the '
        'stored payment state and fee. Does not contact Stripe or expose the checkout client '
        'secret.'
    ),
    responses=documented_errors(401, 403, 404, 409, 503),
)
def read_appraisal_payment(
    application_id: ApplicationId,
    profile: UserProfile = Depends(require_role(UserRole.BORROWER, UserRole.BROKER, UserRole.UNDERWRITER)),
):
    """Read the status visible to the owner, assigned broker or underwriter."""
    try:
        return get_payment_status(application_id, profile.uid, profile.role)
    except GoogleAPICallError:
        raise HTTPException(503, "Payment storage is currently unavailable") from None
