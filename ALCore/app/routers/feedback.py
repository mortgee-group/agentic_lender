"""Authenticated endpoints for borrower support and reviews."""

import logging

from fastapi import APIRouter, Depends, HTTPException, status
from google.api_core.exceptions import GoogleAPICallError

from app.feedback import create_review, create_support_request
from app.models import (
    ReviewCreate,
    ReviewResponse,
    SupportRequestCreate,
    SupportRequestResponse,
    UserProfile,
    UserRole,
)
from app.permissions import require_role


router = APIRouter(tags=["Borrower Feedback"])
logger = logging.getLogger(__name__)


@router.post(
    "/support-requests",
    status_code=status.HTTP_201_CREATED,
    response_model=SupportRequestResponse,
)
def submit_support_request(
    data: SupportRequestCreate,
    profile: UserProfile = Depends(require_role(UserRole.BORROWER)),
) -> SupportRequestResponse:
    """Submit a support enquiry and receive a reference."""

    try:
        return create_support_request(profile.uid, data)
    except GoogleAPICallError:
        # Do not log the enquiry, identity or upstream exception contents.
        logger.warning("Support request persistence failed")
        raise HTTPException(
            status_code=503,
            detail="Support service is currently unavailable",
        ) from None


@router.post(
    "/reviews",
    status_code=status.HTTP_201_CREATED,
    response_model=ReviewResponse,
)
def submit_review(
    data: ReviewCreate,
    profile: UserProfile = Depends(require_role(UserRole.BORROWER)),
) -> ReviewResponse:
    """Submit a rating of the service with an optional comment."""

    try:
        return create_review(profile.uid, data)
    except GoogleAPICallError:
        logger.warning("Review persistence failed")
        raise HTTPException(
            status_code=503,
            detail="Review service is currently unavailable",
        ) from None
