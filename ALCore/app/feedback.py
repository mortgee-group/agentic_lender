"""Private borrower support and review persistence."""

from datetime import datetime, timezone

from app.firebase import db
from app.models import (
    ReviewCreate,
    ReviewResponse,
    SupportRequestCreate,
    SupportRequestResponse,
)


def create_support_request(
    borrower_id: str,
    data: SupportRequestCreate,
) -> SupportRequestResponse:
    """Store a support enquiry and acknowledge its submission."""

    now = datetime.now(timezone.utc)
    reference = db.collection("supportRequests").document()

    # Ownership and status are determined by AL-Core, not the client.
    reference.create({
        "borrowerId": borrower_id,
        "subject": data.subject,
        "message": data.message,
        "status": "SUBMITTED",
        "createdAt": now,
    })

    return SupportRequestResponse(
        requestId=reference.id,
        status="SUBMITTED",
        createdAt=now,
    )


def create_review(
    borrower_id: str,
    data: ReviewCreate,
) -> ReviewResponse:
    """Store a private rating and optional review comment."""

    now = datetime.now(timezone.utc)
    reference = db.collection("reviews").document()

    reference.create({
        "borrowerId": borrower_id,
        "rating": data.rating,
        "comment": data.comment,
        "createdAt": now,
    })

    return ReviewResponse(
        reviewId=reference.id,
        rating=data.rating,
        createdAt=now,
    )
