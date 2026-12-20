"""Authenticated endpoints for borrower support and reviews."""

import logging

from fastapi import APIRouter, Depends, HTTPException, Path, Query, status
from google.api_core.exceptions import GoogleAPICallError

from app.feedback import (
    create_review,
    create_support_request,
    get_review,
    get_support_request,
    list_reviews,
    list_support_requests,
)
from app.models import (
    ReviewCreate,
    ReviewDetail,
    ReviewResponse,
    SupportRequestCreate,
    SupportRequestDetail,
    SupportRequestResponse,
    UserProfile,
    UserRole,
)
from app.api_docs import documented_errors, request_examples
from app.permissions import require_role


router = APIRouter(tags=["Borrower Feedback"])
logger = logging.getLogger(__name__)


@router.post(
    "/support-requests",
    status_code=status.HTTP_201_CREATED,
    response_model=SupportRequestResponse,
    summary='Submit support request',
    description=(
        '**Access:** borrower only. Subject and message are persisted with the authenticated '
        'borrower identity. Do not send sensitive documents or credentials.'
    ),
    responses=documented_errors(401, 403, 503),
    openapi_extra=request_examples(
        {
            'support': {
                'summary': 'Synthetic support request',
                'value': {
                    'subject': 'Application query',
                    'message': 'I need help reading my application status.',
                },
            },
        },
    ),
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
    summary='Submit rating and review',
    description=(
        '**Access:** borrower only. Persists an integer rating from 1 to 5 and an optional '
        'comment.'
    ),
    responses=documented_errors(401, 403, 503),
    openapi_extra=request_examples(
        {
            'review': {
                'summary': 'Synthetic review',
                'value': {'rating': 5, 'comment': 'Easy to use.'},
            },
        },
    ),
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


@router.get(
    "/support-requests",
    response_model=list[SupportRequestDetail],
    summary='List my support requests',
    description=(
        '**Access:** borrower only. Returns a bounded list of own requests, not a public inbox. '
        'Limit is 1–100.'
    ),
    responses=documented_errors(401, 403, 503),
)
def get_my_support_requests(
    limit: int = Query(default=50, ge=1, le=100),
    profile: UserProfile = Depends(require_role(UserRole.BORROWER)),
) -> list[SupportRequestDetail]:
    """List the signed-in borrower's support enquiries."""

    try:
        return list_support_requests(profile.uid, limit)
    except GoogleAPICallError:
        logger.warning("Support request retrieval failed")
        raise HTTPException(503, "Support service is currently unavailable") from None


@router.get(
    "/support-requests/{request_id}",
    response_model=SupportRequestDetail,
    summary='Read my support request',
    description=(
        '**Access:** borrower only. Returns a single owned request; missing or foreign records '
        'both return 404.'
    ),
    responses=documented_errors(401, 403, 404, 503),
)
def get_my_support_request(
    request_id: str = Path(min_length=1, max_length=128, pattern=r"^[A-Za-z0-9_-]+$"),
    profile: UserProfile = Depends(require_role(UserRole.BORROWER)),
) -> SupportRequestDetail:
    """Retrieve a support enquiry belonging to the signed-in borrower."""

    try:
        return get_support_request(profile.uid, request_id)
    except GoogleAPICallError:
        logger.warning("Support request retrieval failed")
        raise HTTPException(503, "Support service is currently unavailable") from None


@router.get(
    "/reviews",
    response_model=list[ReviewDetail],
    summary='List my reviews',
    description=(
        '**Access:** borrower only. Returns a bounded list of own submitted reviews. Limit is '
        '1–100.'
    ),
    responses=documented_errors(401, 403, 503),
)
def get_my_reviews(
    limit: int = Query(default=50, ge=1, le=100),
    profile: UserProfile = Depends(require_role(UserRole.BORROWER)),
) -> list[ReviewDetail]:
    """List the signed-in borrower's reviews."""

    try:
        return list_reviews(profile.uid, limit)
    except GoogleAPICallError:
        logger.warning("Review retrieval failed")
        raise HTTPException(503, "Review service is currently unavailable") from None


@router.get(
    "/reviews/{review_id}",
    response_model=ReviewDetail,
    summary='Read my review',
    description=(
        '**Access:** borrower only. Retrieves one owned review; missing or foreign records both '
        'return 404.'
    ),
    responses=documented_errors(401, 403, 404, 503),
)
def get_my_review(
    review_id: str = Path(min_length=1, max_length=128, pattern=r"^[A-Za-z0-9_-]+$"),
    profile: UserProfile = Depends(require_role(UserRole.BORROWER)),
) -> ReviewDetail:
    """Retrieve a review belonging to the signed-in borrower."""

    try:
        return get_review(profile.uid, review_id)
    except GoogleAPICallError:
        logger.warning("Review retrieval failed")
        raise HTTPException(503, "Review service is currently unavailable") from None
