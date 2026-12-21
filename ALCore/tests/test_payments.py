"""Mocked Stripe and Firestore tests; no real payments or credentials required."""

from copy import deepcopy
from datetime import datetime, timedelta, timezone
from unittest.mock import Mock, MagicMock

import httpx
import pytest
from fastapi import HTTPException
from fastapi.testclient import TestClient

from app import payments, stripe_client, main, permissions
from app.auth import verify_firebase_token
from app.models import UserProfile, UserRole


APP_ID = "app-synthetic"
BORROWER = "borrower-test"


@pytest.fixture
def env(monkeypatch):
    state = {"borrowerId": BORROWER, "brokerId": "broker-test", "lifecycleStatus": "APPLIED"}
    db = MagicMock()
    ref = db.collection.return_value.document.return_value
    snapshot = ref.get.return_value
    snapshot.exists = True
    snapshot.to_dict.side_effect = lambda: deepcopy(state)
    transaction = db.transaction.return_value
    transaction.update.side_effect = lambda _, updates: state.update(deepcopy(updates))
    monkeypatch.setattr(payments, "db", db)
    monkeypatch.setattr(payments.firestore, "transactional", lambda fn: fn)
    monkeypatch.setenv("STRIPE_SECRET_KEY", "sk_test_synthetic")
    monkeypatch.setenv("STRIPE_PUBLISHABLE_KEY", "pk_test_synthetic")
    monkeypatch.setenv("APPRAISAL_FEE_CENTS", "5000")

    def intent(status="requires_payment_method", **overrides):
        return {
            "id": "pi_synthetic",
            "object": "payment_intent",
            "livemode": False,
            "currency": "eur",
            "amount": state.get("appraisalFeeAmountCents", 5000),
            "amount_received": 5000 if status == "succeeded" else 0,
            "status": status,
            "client_secret": "pi_synthetic_secret_example",
            "metadata": {
                "application_id": APP_ID,
                "appraisal_reservation": state.get("appraisalPaymentReservation"),
            },
            **overrides,
        }

    create = Mock(side_effect=lambda *_: intent())
    retrieve = Mock(side_effect=lambda *_: intent())
    monkeypatch.setattr(stripe_client, "create_intent", create)
    monkeypatch.setattr(stripe_client, "retrieve_intent", retrieve)
    return state, transaction, snapshot, intent, create, retrieve


def test_create_and_resume_checkout(env, monkeypatch):
    state, transaction, _, _, create, retrieve = env
    first = payments.start_payment(APP_ID, BORROWER)
    assert first["appraisalPaymentStatus"] == "PENDING"
    assert first["clientSecret"] == "pi_synthetic_secret_example"
    assert first["publishableKey"] == "pk_test_synthetic"
    assert state["appraisalPaymentId"] == "pi_synthetic"
    assert "clientSecret" not in state
    assert "client_secret" not in state
    reservation = state["appraisalPaymentReservation"]
    create.assert_called_once_with(5000, reservation, APP_ID)

    # Fee configuration changes must not alter a previously created intent.
    monkeypatch.setenv("APPRAISAL_FEE_CENTS", "7000")
    second = payments.start_payment(APP_ID, BORROWER)
    assert second["appraisalFeeAmountCents"] == 5000
    assert state["appraisalPaymentReservation"] == reservation
    create.assert_called_once()
    retrieve.assert_called_once_with("pi_synthetic")


def test_verify_success_and_idempotent_repeat(env):
    state, transaction, _, intent, create, retrieve = env
    payments.start_payment(APP_ID, BORROWER)
    retrieve.side_effect = lambda _: intent("succeeded")
    result = payments.verify_payment(APP_ID, BORROWER)
    assert result["appraisalPaymentStatus"] == "PAID"
    assert isinstance(state["appraisalPaidAt"], datetime)
    assert "clientSecret" not in result
    assert state["lifecycleStatus"] == "APPLIED"
    payments.require_paid_appraisal(state)
    previous_writes = transaction.update.call_count
    assert payments.verify_payment(APP_ID, BORROWER) == result
    assert payments.start_payment(APP_ID, BORROWER) == result
    assert transaction.update.call_count == previous_writes
    retrieve.assert_called_once()
    create.assert_called_once()


@pytest.mark.parametrize("status,expected", [
    ("processing", "PENDING"),
    ("requires_action", "PENDING"),
    ("requires_capture", "PENDING"),
    ("requires_payment_method", "PENDING"),
    ("canceled", "FAILED"),
])
def test_unconfirmed_intent_is_not_paid(env, status, expected):
    state, _, _, intent, _, retrieve = env
    payments.start_payment(APP_ID, BORROWER)
    retrieve.side_effect = lambda _: intent(status)
    result = payments.verify_payment(APP_ID, BORROWER)
    assert result["appraisalPaymentStatus"] == expected
    assert state.get("appraisalPaidAt") is None
    with pytest.raises(HTTPException) as error:
        payments.require_paid_appraisal(state)
    assert error.value.status_code == 409


def test_declined_card_reuses_same_intent(env):
    state, _, _, intent, create, retrieve = env
    payments.start_payment(APP_ID, BORROWER)
    retrieve.side_effect = lambda _: intent("requires_payment_method", last_payment_error={"code": "card_declined"})
    assert payments.verify_payment(APP_ID, BORROWER)["appraisalPaymentStatus"] == "FAILED"
    result = payments.start_payment(APP_ID, BORROWER)
    assert result["clientSecret"] == "pi_synthetic_secret_example"
    create.assert_called_once()


@pytest.mark.parametrize("overrides", [
    {"id": "pi_other"},
    {"livemode": True},
    {"currency": "usd"},
    {"amount": 1},
    {"amount_received": 1},
    {"metadata": {"application_id": "other", "appraisal_reservation": "other"}},
    {"metadata": {}},
])
def test_mismatched_intent_does_not_unlock(env, overrides):
    state, transaction, _, intent, _, retrieve = env
    payments.start_payment(APP_ID, BORROWER)
    retrieve.side_effect = lambda _: intent("succeeded", **overrides)
    writes = transaction.update.call_count
    with pytest.raises(HTTPException) as error:
        payments.verify_payment(APP_ID, BORROWER)
    assert error.value.status_code == 409
    assert state["appraisalPaymentStatus"] == "PENDING"
    assert transaction.update.call_count == writes


def test_failed_create_retries_same_reservation(env):
    state, _, _, intent, create, _ = env
    create.side_effect = HTTPException(503, "Offline")
    with pytest.raises(HTTPException):
        payments.start_payment(APP_ID, BORROWER)
    previous = state["appraisalPaymentReservation"]
    assert state.get("appraisalPaymentId") is None
    create.side_effect = lambda *_: intent()
    payments.start_payment(APP_ID, BORROWER)
    assert create.call_args_list[0] == create.call_args_list[1]
    assert state["appraisalPaymentReservation"] == previous


def test_expired_unknown_create_cannot_double_charge(env):
    state, _, _, _, create, _ = env
    create.side_effect = HTTPException(503, "Offline")
    with pytest.raises(HTTPException):
        payments.start_payment(APP_ID, BORROWER)
    state["appraisalPaymentReservedAt"] = datetime.now(timezone.utc) - timedelta(hours=25)
    with pytest.raises(HTTPException) as error:
        payments.start_payment(APP_ID, BORROWER)
    assert error.value.status_code == 409
    create.assert_called_once()


def test_upstream_failure_keeps_pending(env):
    state, _, _, _, _, retrieve = env
    payments.start_payment(APP_ID, BORROWER)
    retrieve.side_effect = HTTPException(503, "Offline")
    with pytest.raises(HTTPException):
        payments.verify_payment(APP_ID, BORROWER)
    assert state["appraisalPaymentStatus"] == "PENDING"


@pytest.mark.parametrize("key", ["", "sk_live_demo", "pk_test_demo"])
def test_missing_or_live_secret_rejected_without_writes(env, monkeypatch, key):
    _, transaction, _, _, create, _ = env
    monkeypatch.setenv("STRIPE_SECRET_KEY", key)
    with pytest.raises(HTTPException) as error:
        payments.start_payment(APP_ID, BORROWER)
    assert error.value.status_code == 503
    transaction.update.assert_not_called()
    create.assert_not_called()


def test_unauthorised_borrower_and_missing_application(env):
    _, transaction, snapshot, _, create, retrieve = env
    for method in (payments.start_payment, payments.verify_payment):
        with pytest.raises(HTTPException) as error:
            method(APP_ID, "another")
        assert error.value.status_code == 403
    snapshot.exists = False
    with pytest.raises(HTTPException) as error:
        payments.start_payment(APP_ID, BORROWER)
    assert error.value.status_code == 404
    transaction.update.assert_not_called()
    create.assert_not_called()
    retrieve.assert_not_called()


@pytest.mark.parametrize("role,uid,expected", [
    ("borrower", BORROWER, 200),
    ("borrower", "other", 403),
    ("broker", "broker-test", 200),
    ("broker", "other", 403),
    ("underwriter", "staff", 200),
])
def test_payment_status_access(env, monkeypatch, role, uid, expected):
    _, _, _, _, create, retrieve = env
    profile = UserProfile(uid=uid, email="synthetic@example.com", role=UserRole(role))
    monkeypatch.setitem(main.app.dependency_overrides, verify_firebase_token, lambda: {"uid": uid})
    monkeypatch.setattr(permissions, "get_user_profile", lambda _: profile)
    response = TestClient(main.app).get(f"/applications/{APP_ID}/appraisal-payment")
    assert response.status_code == expected
    if expected == 200:
        assert response.json()["appraisalPaymentStatus"] == "UNPAID"
        assert "clientSecret" not in response.json()
    create.assert_not_called()
    retrieve.assert_not_called()


@pytest.mark.parametrize("role,uid,expected", [
    ("borrower", BORROWER, 200),
    ("borrower", "other", 403),
    ("broker", "broker-test", 403),
    ("underwriter", "staff", 403),
])
def test_checkout_endpoint_uses_auth_and_server_fee(env, monkeypatch, role, uid, expected):
    _, _, _, _, create, _ = env
    profile = UserProfile(uid=uid, email="synthetic@example.com", role=UserRole(role))
    monkeypatch.setitem(main.app.dependency_overrides, verify_firebase_token, lambda: {"uid": uid})
    monkeypatch.setattr(permissions, "get_user_profile", lambda _: profile)
    response = TestClient(main.app).post(
        f"/applications/{APP_ID}/appraisal-payment",
        json={"amount": 1, "appraisalPaymentStatus": "PAID"},
    )
    assert response.status_code == expected
    if expected == 200:
        assert response.json()["appraisalFeeAmountCents"] == 5000
        assert response.json()["appraisalPaymentStatus"] == "PENDING"
        assert response.headers["Cache-Control"] == "no-store"
    else:
        create.assert_not_called()


def test_verify_endpoint_ignores_client_paid_claim(env, monkeypatch):
    payments.start_payment(APP_ID, BORROWER)
    profile = UserProfile(uid=BORROWER, email="synthetic@example.com", role=UserRole.BORROWER)
    monkeypatch.setitem(main.app.dependency_overrides, verify_firebase_token, lambda: {"uid": BORROWER})
    monkeypatch.setattr(permissions, "get_user_profile", lambda _: profile)
    response = TestClient(main.app).post(
        f"/applications/{APP_ID}/appraisal-payment/verify",
        json={"appraisalPaymentStatus": "PAID", "paymentIntentId": "pi_other"},
    )
    assert response.status_code == 200
    assert response.json()["appraisalPaymentStatus"] == "PENDING"
    assert "clientSecret" not in response.json()


@pytest.mark.parametrize("method,path", [
    ("GET", ""),
    ("POST", ""),
    ("POST", "/verify"),
])
def test_payment_routes_require_authentication(method, path):
    response = TestClient(main.app).request(method, f"/applications/{APP_ID}/appraisal-payment{path}")
    assert response.status_code == 401


def test_stripe_client_uses_fixed_url_and_idempotency(monkeypatch):
    monkeypatch.setenv("STRIPE_SECRET_KEY", "sk_test_synthetic")
    client = MagicMock()
    client.__enter__.return_value = client
    client.request.return_value = httpx.Response(
        200, json={"object": "payment_intent", "id": "pi_test"},
        request=httpx.Request("POST", stripe_client.STRIPE_API_URL),
    )
    constructor = Mock(return_value=client)
    monkeypatch.setattr(stripe_client.httpx, "Client", constructor)
    stripe_client.create_intent(5000, "reservation", APP_ID)
    constructor.assert_called_once_with(auth=("sk_test_synthetic", ""), timeout=15.0, follow_redirects=False)
    method, url = client.request.call_args.args
    assert method == "POST"
    assert url == "https://api.stripe.com/v1/payment_intents"
    args = client.request.call_args.kwargs
    assert args["headers"] == {
        "Stripe-Version": "2026-12-16.endive",
        "Idempotency-Key": "appraisal-reservation",
    }
    assert args["data"] == {
        "amount": 5000,
        "currency": "eur",
        "allowed_payment_method_types[]": "card",
        "capture_method": "automatic",
        "metadata[application_id]": APP_ID,
        "metadata[appraisal_reservation]": "reservation",
    }

    client.request.reset_mock()
    stripe_client.retrieve_intent("pi_test")
    client.request.assert_called_once_with(
        "GET", "https://api.stripe.com/v1/payment_intents/pi_test",
        data=None, headers={"Stripe-Version": "2026-12-16.endive"},
    )
