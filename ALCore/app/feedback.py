"""Private borrower support and review persistence."""

from datetime import datetime, timezone

from fastapi import HTTPException
from google.cloud.firestore_v1 import FieldFilter

from app.firebase import db
from app.models import (
    ReviewCreate,
    ReviewDetail,
    ReviewResponse,
    SupportRequestCreate,
    SupportRequestDetail,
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


def _list_owned_records(collection: str, borrower_id: str, limit: int):
    # Filter by the authenticated owner in Firestore before reading records.
    query = db.collection(collection).where(
        filter=FieldFilter("borrowerId", "==", borrower_id)
    ).limit(limit)

    for snapshot in query.stream():
        record = snapshot.to_dict() or {}
        # Defence in depth: never return a record with another owner.
        if record.get("borrowerId") == borrower_id:
            yield snapshot.id, record


def _get_owned_record(collection: str, record_id: str, borrower_id: str) -> dict:
    snapshot = db.collection(collection).document(record_id).get()
    record = snapshot.to_dict() if snapshot.exists else None

    # Return the same response for missing and foreign records.
    if not record or record.get("borrowerId") != borrower_id:
        raise HTTPException(status_code=404, detail="Feedback record not found")

    return record


def _support_detail(record_id: str, record: dict) -> SupportRequestDetail:
    return SupportRequestDetail(
        requestId=record_id,
        subject=record["subject"],
        message=record["message"],
        status=record["status"],
        createdAt=record["createdAt"],
    )


def _review_detail(record_id: str, record: dict) -> ReviewDetail:
    return ReviewDetail(
        reviewId=record_id,
        rating=record["rating"],
        comment=record.get("comment"),
        createdAt=record["createdAt"],
    )


def list_support_requests(borrower_id: str, limit: int) -> list[SupportRequestDetail]:
    return [
        _support_detail(record_id, record)
        for record_id, record in _list_owned_records("supportRequests", borrower_id, limit)
    ]


def get_support_request(borrower_id: str, request_id: str) -> SupportRequestDetail:
    record = _get_owned_record("supportRequests", request_id, borrower_id)
    return _support_detail(request_id, record)


def list_reviews(borrower_id: str, limit: int) -> list[ReviewDetail]:
    return [
        _review_detail(record_id, record)
        for record_id, record in _list_owned_records("reviews", borrower_id, limit)
    ]


def get_review(borrower_id: str, review_id: str) -> ReviewDetail:
    record = _get_owned_record("reviews", review_id, borrower_id)
    return _review_detail(review_id, record)
