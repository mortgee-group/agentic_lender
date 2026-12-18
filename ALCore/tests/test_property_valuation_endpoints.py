from unittest.mock import AsyncMock, Mock

import httpx
import pytest

from fastapi.testclient import TestClient

import app.main as main_module

from app.main import app
from app.auth import verify_firebase_token
from app.models import UserProfile, UserRole


client = TestClient(app)

ENDPOINT = "/property-valuations"


def valid_property():
    """Synthetic property details for endpoint testing."""

    return {
        "county": "Kilkenny",
        "floor_area": 120,
        "bedrooms": 3,
        "bathrooms": 2,
        "year_built": 2005,
        "property_type": "SEMI_DETACHED",
        "ber_rating": "B2",
    }


@pytest.fixture(autouse=True)
def restore_dependency_overrides():
    """Prevent authentication overrides leaking between tests."""

    original_overrides = app.dependency_overrides.copy()

    yield

    app.dependency_overrides.clear()
    app.dependency_overrides.update(original_overrides)


@pytest.fixture
def authenticate_user(monkeypatch):
    """
    Mock Firebase identity and Firestore profile retrieval.

    The real role-checking dependency remains active.
    """

    def authenticate(role):
        app.dependency_overrides[verify_firebase_token] = (
            lambda: {
                "uid": "synthetic-user-123",
                "email": "test@example.com",
            }
        )

        profile = UserProfile(
            uid="synthetic-user-123",
            email="test@example.com",
            role=role,
            display_name="Synthetic Test User",
        )

        monkeypatch.setattr(
            "app.permissions.get_user_profile",
            Mock(return_value=profile),
        )

        return profile

    return authenticate


@pytest.fixture
def mock_prediction(monkeypatch):
    """Mock AL-AI without making an external HTTP request."""

    prediction = AsyncMock(
        return_value={
            "model": "rf",
            "prediction": 509479.25,
        }
    )

    monkeypatch.setattr(
        main_module,
        "predict_property_value",
        prediction,
    )

    return prediction


# ============================================================
# Successful borrower requests
# ============================================================


def test_borrower_can_request_property_valuation(
    authenticate_user,
    mock_prediction,
):
    authenticate_user(UserRole.BORROWER)

    response = client.post(
        ENDPOINT,
        json=valid_property(),
    )

    assert response.status_code == 200

    assert response.json() == {
        "model": "rf",
        "prediction": 509479.25,
    }

    mock_prediction.assert_awaited_once_with(
        valid_property()
    )


def test_property_valuation_normalises_input(
    authenticate_user,
    mock_prediction,
):
    authenticate_user(UserRole.BORROWER)

    data = valid_property()

    data.update({
        "county": " kilkenny ",
        "property_type": "Semi-Detached",
        "ber_rating": " b2 ",
    })

    response = client.post(
        ENDPOINT,
        json=data,
    )

    assert response.status_code == 200

    mock_prediction.assert_awaited_once_with(
        valid_property()
    )


def test_property_valuation_does_not_persist_application_data(
    authenticate_user,
    mock_prediction,
    monkeypatch,
):
    authenticate_user(UserRole.BORROWER)

    persistence_functions = [
        "create_application",
        "get_application",
        "save_valuation",
        "save_ai_decision",
        "save_underwriter_decision",
        "tokenize_approved_application",
    ]

    mocks = {}

    for function_name in persistence_functions:
        function_mock = Mock()

        monkeypatch.setattr(
            main_module,
            function_name,
            function_mock,
        )

        mocks[function_name] = function_mock

    response = client.post(
        ENDPOINT,
        json=valid_property(),
    )

    assert response.status_code == 200

    mock_prediction.assert_awaited_once()

    for function_mock in mocks.values():
        function_mock.assert_not_called()


# ============================================================
# Authentication and authorisation
# ============================================================


def test_property_valuation_requires_authentication(
    mock_prediction,
):
    response = client.post(
        ENDPOINT,
        json=valid_property(),
    )

    assert response.status_code == 401

    mock_prediction.assert_not_awaited()


def test_property_valuation_rejects_invalid_token(
    mock_prediction,
    monkeypatch,
):
    from app.auth import auth

    mock_verify = Mock(
        side_effect=ValueError("Invalid synthetic token")
    )

    monkeypatch.setattr(
        auth,
        "verify_id_token",
        mock_verify,
    )

    response = client.post(
        ENDPOINT,
        json=valid_property(),
        headers={
            "Authorization": "Bearer invalid-test-token",
        },
    )

    assert response.status_code == 401

    mock_prediction.assert_not_awaited()


@pytest.mark.parametrize(
    "role",
    [
        UserRole.BROKER,
        UserRole.UNDERWRITER,
    ],
)
def test_property_valuation_rejects_non_borrowers(
    role,
    authenticate_user,
    mock_prediction,
):
    authenticate_user(role)

    response = client.post(
        ENDPOINT,
        json=valid_property(),
    )

    assert response.status_code == 403
    assert response.json()["detail"] == "Insufficient permissions"

    mock_prediction.assert_not_awaited()


def test_property_valuation_requires_user_profile(
    authenticate_user,
    mock_prediction,
    monkeypatch,
):
    authenticate_user(UserRole.BORROWER)

    monkeypatch.setattr(
        "app.permissions.get_user_profile",
        Mock(return_value=None),
    )

    response = client.post(
        ENDPOINT,
        json=valid_property(),
    )

    assert response.status_code == 403
    assert response.json()["detail"] == "User profile not found"

    mock_prediction.assert_not_awaited()


# ============================================================
# Request validation
# ============================================================


@pytest.mark.parametrize(
    "field",
    [
        "county",
        "floor_area",
        "bedrooms",
        "bathrooms",
        "year_built",
        "property_type",
        "ber_rating",
    ],
)
def test_property_valuation_requires_all_fields(
    field,
    authenticate_user,
    mock_prediction,
):
    authenticate_user(UserRole.BORROWER)

    data = valid_property()
    del data[field]

    response = client.post(
        ENDPOINT,
        json=data,
    )

    assert response.status_code == 422

    mock_prediction.assert_not_awaited()


@pytest.mark.parametrize(
    "field,value",
    [
        ("county", ""),
        ("floor_area", -100),
        ("bedrooms", -1),
        ("bathrooms", 1.5),
        ("year_built", 1700),
        ("property_type", "INVALID"),
        ("property_type", "COMMERCIAL"),
        ("ber_rating", "INVALID"),
    ],
)
def test_property_valuation_rejects_invalid_input(
    field,
    value,
    authenticate_user,
    mock_prediction,
):
    authenticate_user(UserRole.BORROWER)

    data = valid_property()
    data[field] = value

    response = client.post(
        ENDPOINT,
        json=data,
    )

    assert response.status_code == 422

    mock_prediction.assert_not_awaited()


@pytest.mark.parametrize(
    "field,value",
    [
        ("applicationId", "application-123"),
        ("borrowerId", "borrower-123"),
        ("householdAnnualGrossIncome", 75000),
        ("existingDebtLiabilities", 10000),
        ("deposit", 50000),
    ],
)
def test_property_valuation_rejects_extra_fields(
    field,
    value,
    authenticate_user,
    mock_prediction,
):
    authenticate_user(UserRole.BORROWER)

    data = valid_property()
    data[field] = value

    response = client.post(
        ENDPOINT,
        json=data,
    )

    assert response.status_code == 422

    mock_prediction.assert_not_awaited()


@pytest.mark.parametrize(
    "error",
    [
        httpx.ConnectError("Synthetic connection failure"),
        httpx.ReadTimeout("Synthetic timeout"),
    ],
)
def test_property_valuation_returns_503_when_unavailable(
    error,
    authenticate_user,
    mock_prediction,
):
    authenticate_user(UserRole.BORROWER)

    mock_prediction.side_effect = error

    response = client.post(
        ENDPOINT,
        json=valid_property(),
    )

    assert response.status_code == 503

    assert response.json()["detail"] == (
        "Property valuation service is currently unavailable"
    )


@pytest.mark.parametrize(
    "status_code",
    [401, 403, 422, 429, 500, 503],
)
def test_property_valuation_returns_502_for_upstream_errors(
    status_code,
    authenticate_user,
    mock_prediction,
):
    authenticate_user(UserRole.BORROWER)

    mock_prediction.side_effect = httpx.HTTPStatusError(
        "Synthetic upstream error",
        request=httpx.Request(
            "POST",
            "http://localhost:5000/api/v1/ml/predict/rf",
        ),
        response=httpx.Response(status_code),
    )

    response = client.post(
        ENDPOINT,
        json=valid_property(),
    )

    assert response.status_code == 502

    assert response.json()["detail"] == (
        "Property valuation service returned an error"
    )


@pytest.mark.parametrize(
    "upstream_response",
    [
        {},
        None,
        [],
        {"model": "knn", "prediction": 350000},
        {"model": "rf"},
        {"model": "rf", "prediction": -100},
        {"model": "rf", "prediction": 0},
        {"model": "rf", "prediction": float("nan")},
        {"model": "rf", "prediction": float("inf")},
        {"model": "rf", "prediction": "350000"},
        {"model": "rf", "prediction": True},
    ],
)
def test_property_valuation_rejects_invalid_upstream_response(
    upstream_response,
    authenticate_user,
    mock_prediction,
):
    authenticate_user(UserRole.BORROWER)

    mock_prediction.return_value = upstream_response

    response = client.post(
        ENDPOINT,
        json=valid_property(),
    )

    assert response.status_code == 502

    assert response.json()["detail"] == (
        "Property valuation service returned an invalid response"
    )


def test_property_valuation_rejects_invalid_upstream_json(
    authenticate_user,
    mock_prediction,
):
    authenticate_user(UserRole.BORROWER)

    mock_prediction.side_effect = ValueError(
        "Synthetic JSON decoding failure"
    )

    response = client.post(
        ENDPOINT,
        json=valid_property(),
    )

    assert response.status_code == 502

    assert response.json()["detail"] == (
        "Property valuation service returned an invalid response"
    )


def test_property_valuation_does_not_expose_upstream_metadata(
    authenticate_user,
    mock_prediction,
):
    authenticate_user(UserRole.BORROWER)

    mock_prediction.return_value = {
        "model": "rf",
        "prediction": 509479.25,
        "internal_metadata": "synthetic-internal-value",
    }

    response = client.post(
        ENDPOINT,
        json=valid_property(),
    )

    assert response.status_code == 200

    assert response.json() == {
        "model": "rf",
        "prediction": 509479.25,
    }
