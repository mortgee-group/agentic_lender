"""Persist server-owned appraisal payment state and verify Stripe sandbox results."""

import os
import uuid
from datetime import datetime, timedelta, timezone

from fastapi import HTTPException
from google.cloud import firestore

from app.firebase import db
from app.models import AppraisalPaymentStatus, ApplicationStatus, UserRole
from app import stripe_client


def configured_fee_cents() -> int:
    try:
        amount = int(os.getenv("APPRAISAL_FEE_CENTS", "5000"))
    except ValueError:
        raise HTTPException(503, "Appraisal fee is not configured correctly") from None
    if not 50 <= amount <= 99_999_999:
        raise HTTPException(503, "Appraisal fee is not configured correctly")
    return amount


def require_paid_appraisal(application) -> None:
    """Fail closed for legacy, unpaid or incomplete payment evidence."""
    def value(key):
        if isinstance(application, dict):
            return application.get(key)
        return getattr(application, key, None)

    amount = value("appraisalFeeAmountCents")
    if (
        value("appraisalPaymentStatus") != AppraisalPaymentStatus.PAID
        or type(amount) is not int
        or amount < 50
        or not stripe_client.is_intent_id(value("appraisalPaymentId"))
        or not isinstance(value("appraisalPaidAt"), datetime)
    ):
        raise HTTPException(409, "Appraisal fee payment is required before assessment")


def _application_record(snapshot, uid, role):
    if not snapshot.exists:
        raise HTTPException(404, "Application not found")
    record = snapshot.to_dict()
    if (
        (role == UserRole.BORROWER and record.get("borrowerId") == uid)
        or (role == UserRole.BROKER and record.get("brokerId") == uid)
        or role == UserRole.UNDERWRITER
    ):
        return record
    raise HTTPException(403, "Insufficient permissions")


def _ref(application_id):
    return db.collection("applications").document(application_id)


def _read(application_id, uid, role):
    return _application_record(_ref(application_id).get(), uid, role)


def _status(record):
    return record.get("appraisalPaymentStatus") or AppraisalPaymentStatus.UNPAID.value


def _response(application_id, record):
    if _status(record) == AppraisalPaymentStatus.PAID:
        require_paid_appraisal(record)
    amount = record.get("appraisalFeeAmountCents")
    return {
        "applicationId": application_id,
        "appraisalPaymentStatus": _status(record),
        "appraisalFeeAmountCents": amount if amount is not None else configured_fee_cents(),
        "currency": "eur",
        "appraisalPaymentId": record.get("appraisalPaymentId"),
        "appraisalPaidAt": record.get("appraisalPaidAt"),
    }


def get_payment_status(application_id, uid, role):
    return _response(application_id, _read(application_id, uid, role))


def _reserve(application_id, uid):
    """Freeze fee and an idempotency key before any external write."""
    reference = _ref(application_id)
    now = datetime.now(timezone.utc)
    reservation_id = uuid.uuid4().hex

    @firestore.transactional
    def reserve(transaction):
        record = _application_record(reference.get(transaction=transaction), uid, UserRole.BORROWER)
        if _status(record) == AppraisalPaymentStatus.PAID:
            require_paid_appraisal(record)
            return record
        if record.get("lifecycleStatus") != ApplicationStatus.APPLIED:
            raise HTTPException(409, "Only applied mortgages can start an appraisal payment")
        if record.get("appraisalPaymentReservation"):
            if (
                not isinstance(record["appraisalPaymentReservation"], str)
                or type(record.get("appraisalFeeAmountCents")) is not int
                or not 50 <= record["appraisalFeeAmountCents"] <= 99_999_999
            ):
                raise HTTPException(409, "Payment reservation requires administrator reconciliation")
            # Never recreate an ambiguous intent after Stripe may have expired its idempotency key.
            reserved_at = record.get("appraisalPaymentReservedAt")
            if not record.get("appraisalPaymentId") and (
                not isinstance(reserved_at, datetime)
                or reserved_at.tzinfo is None
                or now - reserved_at >= timedelta(hours=23)
            ):
                raise HTTPException(409, "Payment creation requires administrator reconciliation")
            return record
        if record.get("appraisalPaymentId"):
            raise HTTPException(409, "Payment reference requires administrator reconciliation")
        updates = {
            "appraisalPaymentStatus": AppraisalPaymentStatus.PENDING.value,
            "appraisalFeeAmountCents": configured_fee_cents(),
            "appraisalPaymentReservation": reservation_id,
            "appraisalPaymentReservedAt": now,
            "updatedAt": now,
        }
        transaction.update(reference, updates)
        return {**record, **updates}

    return reserve(db.transaction())


def _validate_intent(intent, application_id, record):
    """Validate server-created binding, exact amount and test-mode result."""
    if not isinstance(intent, dict):
        raise HTTPException(502, "Invalid response from Stripe sandbox")
    metadata = intent.get("metadata")
    intent_id = intent.get("id")
    expected = record.get("appraisalFeeAmountCents")
    if (
        not stripe_client.is_intent_id(intent_id)
        or (record.get("appraisalPaymentId") and intent_id != record["appraisalPaymentId"])
        or intent.get("livemode") is not False
        or intent.get("currency") != "eur"
        or type(expected) is not int
        or expected < 50
        or type(intent.get("amount")) is not int
        or intent["amount"] != expected
        or not isinstance(metadata, dict)
        or metadata.get("application_id") != application_id
        or not record.get("appraisalPaymentReservation")
        or metadata.get("appraisal_reservation") != record["appraisalPaymentReservation"]
    ):
        raise HTTPException(409, "Stripe payment does not match the application")

    status = intent.get("status")
    if status == "succeeded":
        if type(intent.get("amount_received")) is not int or intent["amount_received"] != expected:
            raise HTTPException(409, "Stripe payment amount does not match the appraisal fee")
        return AppraisalPaymentStatus.PAID
    if status == "canceled" or (status == "requires_payment_method" and intent.get("last_payment_error")):
        return AppraisalPaymentStatus.FAILED
    if status in ("requires_payment_method", "requires_confirmation", "requires_action", "processing", "requires_capture"):
        return AppraisalPaymentStatus.PENDING
    raise HTTPException(502, "Unrecognised Stripe payment status")


def _persist_intent(application_id, uid, reservation, intent):
    """Bind the returned intent and atomically record the verified status."""
    reference = _ref(application_id)
    now = datetime.now(timezone.utc)

    @firestore.transactional
    def persist(transaction):
        record = _application_record(reference.get(transaction=transaction), uid, UserRole.BORROWER)
        if record.get("appraisalPaymentReservation") != reservation:
            raise HTTPException(409, "Appraisal payment reservation has changed")
        status = _validate_intent(intent, application_id, record)
        if _status(record) == AppraisalPaymentStatus.PAID:
            # Successful payment stays recorded even when a stale concurrent retry finishes.
            require_paid_appraisal(record)
            return record

        updates = {
            "appraisalPaymentId": intent["id"],
            "appraisalPaymentStatus": status.value,
            "updatedAt": now,
        }
        if status == AppraisalPaymentStatus.PAID:
            updates["appraisalPaidAt"] = now
        transaction.update(reference, updates)
        return {**record, **updates}

    return persist(db.transaction())


def start_payment(application_id, uid):
    # Authorisation before configuration checks or Stripe calls.
    current = _read(application_id, uid, UserRole.BORROWER)
    if _status(current) == AppraisalPaymentStatus.PAID:
        require_paid_appraisal(current)
        return _response(application_id, current)
    if current.get("lifecycleStatus") != ApplicationStatus.APPLIED:
        raise HTTPException(409, "Only applied mortgages can start an appraisal payment")
    stripe_client.stripe_secret_key()
    publishable_key = stripe_client.stripe_publishable_key()
    record = _reserve(application_id, uid)
    if _status(record) == AppraisalPaymentStatus.PAID:
        return _response(application_id, record)
    reservation = record["appraisalPaymentReservation"]
    if record.get("appraisalPaymentId"):
        intent = stripe_client.retrieve_intent(record["appraisalPaymentId"])
    else:
        intent = stripe_client.create_intent(record["appraisalFeeAmountCents"], reservation, application_id)
    _validate_intent(intent, application_id, record)
    saved = _persist_intent(application_id, uid, reservation, intent)
    result = _response(application_id, saved)
    if _status(saved) != AppraisalPaymentStatus.PAID:
        if intent["status"] in ("requires_payment_method", "requires_confirmation", "requires_action"):
            secret = intent.get("client_secret")
            if not isinstance(secret, str) or not secret.startswith(intent["id"] + "_secret_"):
                raise HTTPException(502, "Stripe did not return checkout details")
            result["clientSecret"] = secret
            if publishable_key:
                result["publishableKey"] = publishable_key
        elif intent["status"] == "canceled":
            # Never create a second intent for an ambiguous/terminal payment.
            raise HTTPException(409, "Payment was cancelled in Stripe; contact project support")
    return result


def verify_payment(application_id, uid):
    record = _read(application_id, uid, UserRole.BORROWER)
    if _status(record) == AppraisalPaymentStatus.PAID:
        require_paid_appraisal(record)
        return _response(application_id, record)
    if not record.get("appraisalPaymentId") or not record.get("appraisalPaymentReservation"):
        raise HTTPException(409, "Start the appraisal payment before verifying it")
    intent = stripe_client.retrieve_intent(record["appraisalPaymentId"])
    saved = _persist_intent(application_id, uid, record["appraisalPaymentReservation"], intent)
    return _response(application_id, saved)
