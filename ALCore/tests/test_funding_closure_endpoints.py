"""API tests using the real role dependency and mocked persistence."""

from datetime import datetime, timezone
from unittest.mock import patch

import pytest
from fastapi import HTTPException
from fastapi.testclient import TestClient

from app.auth import verify_firebase_token
from app.main import app
from app.models import UserProfile, UserRole


client = TestClient(app)
APP_ID = "APP-001"
STAFF_ID = "underwriter-123"
ACTIONS = [("fund", "fund_application"), ("close", "close_funded_application")]


@pytest.fixture(autouse=True)
def clear_overrides():
    yield
    app.dependency_overrides.clear()


def authenticate(role):
    app.dependency_overrides[verify_firebase_token] = lambda: {"uid": STAFF_ID}
    return UserProfile(uid=STAFF_ID, email="test@example.com", role=role)


def expected_response(action):
    now = datetime.now(timezone.utc)
    common = {"applicationId": APP_ID, "updatedAt": now}
    if action == "fund":
        return {
            **common, "lifecycleStatus": "FUNDED", "fundedAmount": 250000.25,
            "fundedAt": now, "fundedBy": STAFF_ID, "fundingMode": "SIMULATED",
        }
    return {
        **common, "lifecycleStatus": "CLOSED", "closedAt": now,
        "closedBy": STAFF_ID, "closureReason": "SIMULATED_SETTLEMENT",
    }


@pytest.mark.parametrize("action,operation", ACTIONS)
def test_underwriter_can_execute(action, operation):
    profile = authenticate(UserRole.UNDERWRITER)
    expected = expected_response(action)
    with (
        patch("app.permissions.get_user_profile", return_value=profile),
        patch(f"app.main.{operation}", return_value=expected) as persist,
    ):
        response = client.post(f"/applications/{APP_ID}/{action}")
    assert response.status_code == 200
    assert response.json()["applicationId"] == APP_ID
    assert response.json()["lifecycleStatus"] == expected["lifecycleStatus"]
    for key, value in expected.items():
        if isinstance(value, datetime):
            assert datetime.fromisoformat(response.json()[key].replace("Z", "+00:00")) == value
        else:
            assert response.json()[key] == value
    persist.assert_called_once_with(application_id=APP_ID, underwriter_id=STAFF_ID)


@pytest.mark.parametrize("action,operation", ACTIONS)
@pytest.mark.parametrize("role", [UserRole.BORROWER, UserRole.BROKER])
def test_non_underwriter_denied(action, operation, role):
    profile = authenticate(role)
    with (
        patch("app.permissions.get_user_profile", return_value=profile),
        patch(f"app.main.{operation}") as persist,
    ):
        response = client.post(f"/applications/{APP_ID}/{action}")
    assert response.status_code == 403
    persist.assert_not_called()


@pytest.mark.parametrize("action,operation", ACTIONS)
def test_unauthenticated_denied(action, operation):
    with patch(f"app.main.{operation}") as persist:
        response = client.post(f"/applications/{APP_ID}/{action}")
    assert response.status_code == 401
    persist.assert_not_called()


@pytest.mark.parametrize("action,operation", ACTIONS)
@pytest.mark.parametrize("status", [404, 409])
def test_persistence_errors_propagate(action, operation, status):
    profile = authenticate(UserRole.UNDERWRITER)
    with (
        patch("app.permissions.get_user_profile", return_value=profile),
        patch(f"app.main.{operation}", side_effect=HTTPException(status, "Test conflict")),
    ):
        response = client.post(f"/applications/{APP_ID}/{action}")
    assert response.status_code == status


@pytest.mark.parametrize("action,operation", ACTIONS)
def test_client_cannot_override_amount_or_actor(action, operation):
    profile = authenticate(UserRole.UNDERWRITER)
    with (
        patch("app.permissions.get_user_profile", return_value=profile),
        patch(f"app.main.{operation}", return_value=expected_response(action)) as persist,
    ):
        response = client.post(
            f"/applications/{APP_ID}/{action}",
            json={"fundedAmount": 1, "fundedBy": "forged", "closedBy": "forged"},
        )
    assert response.status_code == 200
    persist.assert_called_once_with(application_id=APP_ID, underwriter_id=STAFF_ID)
    if action == "fund":
        assert response.json()["fundedAmount"] == 250000.25
        assert response.json()["fundedBy"] == STAFF_ID
    else:
        assert response.json()["closedBy"] == STAFF_ID
