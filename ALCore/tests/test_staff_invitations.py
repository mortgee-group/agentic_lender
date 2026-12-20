from unittest.mock import Mock

import pytest
from fastapi.testclient import TestClient

from app.main import app
from app.auth import verify_firebase_token


client = TestClient(app)

BROKER_CODE = "broker_code"
UNDERWRITER_CODE = "underwriter_code"


@pytest.fixture
def registration(monkeypatch):

    monkeypatch.setitem(
        app.dependency_overrides,
        verify_firebase_token,
        lambda: {
            "uid": "synthetic-user-001",
            "email": "test@example.com",
        },
    )

    create_profile = Mock(side_effect=lambda profile: profile)

    monkeypatch.setattr(
        "app.main.create_user_profile",
        create_profile,
    )

    return create_profile


def register(role, invitation_code=None):
    return client.post(
        "/users/me",
        json={
            "first_name": "Test",
            "last_name": "User",
            "role": role,
            "invitation_code": invitation_code,
        },
    )


@pytest.mark.parametrize(
    "role,code",
    [
        ("broker", BROKER_CODE),
        ("underwriter", UNDERWRITER_CODE),
        ("borrower", None),
        ("borrower", ""),
    ],
)
def test_valid_registration(registration, role, code):
    response = register(role, code)

    assert response.status_code == 201
    assert response.json()["role"] == role
    assert response.json()["uid"] == "synthetic-user-001"
    assert "invitation_code" not in response.json()

    registration.assert_called_once()

    profile = registration.call_args.args[0]

    assert profile.role.value == role
    assert "invitation_code" not in profile.model_dump()


@pytest.mark.parametrize(
    "role,code",
    [
        ("broker", None),
        ("underwriter", None),
        ("broker", ""),
        ("underwriter", ""),
        ("broker", "incorrect-code"),
        ("underwriter", "incorrect-code"),
        ("broker", UNDERWRITER_CODE),
        ("underwriter", BROKER_CODE),
        ("borrower", BROKER_CODE),
        ("borrower", UNDERWRITER_CODE),
        ("broker", "broker"),
        ("underwriter", "underwriter"),
        ("broker", "a" * 257),
    ],
)
def test_invalid_invitation(registration, role, code):
    response = register(role, code)

    assert response.status_code == 403
    registration.assert_not_called()


def test_invitation_without_authentication(registration, monkeypatch):
    monkeypatch.delitem(
        app.dependency_overrides,
        verify_firebase_token,
    )

    response = register("broker", BROKER_CODE)

    assert response.status_code == 401
    registration.assert_not_called()