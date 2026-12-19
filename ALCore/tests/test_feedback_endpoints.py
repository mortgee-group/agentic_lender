from unittest.mock import Mock, patch

import pytest
from fastapi.testclient import TestClient
from google.api_core.exceptions import ServiceUnavailable

from app.auth import verify_firebase_token
from app.main import app
from app.models import UserProfile, UserRole


client = TestClient(app)
BORROWER = "synthetic-borrower"
SUPPORT = {"subject": "Login issue", "message": "Unable to open the dashboard."}
REVIEW = {"rating": 5, "comment": "Easy to use."}
CASES = [
    ("/support-requests", SUPPORT, "supportRequests", "requestId"),
    ("/reviews", REVIEW, "reviews", "reviewId"),
]


@pytest.fixture(autouse=True)
def restore_overrides():
    original = app.dependency_overrides.copy()
    app.dependency_overrides.clear()
    yield
    app.dependency_overrides.clear()
    app.dependency_overrides.update(original)


@pytest.fixture
def authenticate(monkeypatch):
    def login(role=UserRole.BORROWER):
        app.dependency_overrides[verify_firebase_token] = lambda: {"uid": BORROWER}
        profile = UserProfile(
            uid=BORROWER, email="borrower@example.com", role=role
        )
        monkeypatch.setattr("app.permissions.get_user_profile", Mock(return_value=profile))
    return login


@pytest.fixture
def store(monkeypatch):
    db = Mock()
    ref = db.collection.return_value.document.return_value
    ref.id = "synthetic-feedback-id"
    monkeypatch.setattr("app.feedback.db", db)
    return db, ref


@pytest.mark.parametrize("route,payload,collection,id_key", CASES)
def test_submission_persists_server_owned_record(authenticate, store, route, payload, collection, id_key):
    authenticate()
    db, ref = store
    response = client.post(route, json=payload)

    assert response.status_code == 201
    result = response.json()
    assert result[id_key] == ref.id
    db.collection.assert_called_once_with(collection)
    db.collection.return_value.document.assert_called_once_with()
    ref.create.assert_called_once()
    record = ref.create.call_args.args[0]
    assert record["borrowerId"] == BORROWER
    assert record["createdAt"].tzinfo is not None
    for key, value in payload.items():
        assert record[key] == value
    assert "borrowerId" not in result
    if route == "/support-requests":
        assert record["status"] == result["status"] == "SUBMITTED"
        assert set(result) == {"requestId", "status", "createdAt"}
    else:
        assert result["rating"] == payload["rating"]
        assert set(result) == {"reviewId", "rating", "createdAt"}


@pytest.mark.parametrize("route,payload,collection,id_key", CASES)
def test_missing_authentication_rejected(store, route, payload, collection, id_key):
    response = client.post(route, json=payload)
    assert response.status_code == 401
    store[0].collection.assert_not_called()


@pytest.mark.parametrize("role", [UserRole.BROKER, UserRole.UNDERWRITER])
@pytest.mark.parametrize("route,payload,collection,id_key", CASES)
def test_staff_rejected(authenticate, store, role, route, payload, collection, id_key):
    authenticate(role)
    response = client.post(route, json=payload)
    assert response.status_code == 403
    store[0].collection.assert_not_called()


@pytest.mark.parametrize("route,payload,collection,id_key", CASES)
def test_invalid_token_rejected(store, route, payload, collection, id_key):
    with patch("app.auth.auth.verify_id_token", side_effect=ValueError("Invalid token")):
        response = client.post(route, json=payload, headers={"Authorization": "Bearer synthetic-invalid"})
    assert response.status_code == 401
    store[0].collection.assert_not_called()


@pytest.mark.parametrize("route,payload,collection,id_key", CASES)
def test_missing_profile_rejected(authenticate, store, monkeypatch, route, payload, collection, id_key):
    authenticate()
    monkeypatch.setattr("app.permissions.get_user_profile", Mock(return_value=None))
    response = client.post(route, json=payload)
    assert response.status_code == 403
    store[0].collection.assert_not_called()


@pytest.mark.parametrize("payload", [
    {},
    {"subject": "Help"},
    {"message": "Help"},
    {"subject": " ", "message": "Help"},
    {"subject": "Help", "message": "  "},
    {"subject": "a" * 121, "message": "Help"},
    {"subject": "Help", "message": "a" * 2001},
    {**SUPPORT, "borrowerId": "forged"},
    {**SUPPORT, "status": "RESOLVED"},
    {**SUPPORT, "createdAt": "2026-01-01"},
])
def test_invalid_support_request(authenticate, store, payload):
    authenticate()
    response = client.post("/support-requests", json=payload)
    assert response.status_code == 422
    store[0].collection.assert_not_called()


@pytest.mark.parametrize("payload", [
    {},
    {"rating": 0},
    {"rating": 6},
    {"rating": True},
    {"rating": 3.5},
    {"rating": "5"},
    {"rating": 5, "comment": " "},
    {"rating": 5, "comment": "a" * 1001},
    {**REVIEW, "borrowerId": "forged"},
    {**REVIEW, "createdAt": "2026-01-01"},
])
def test_invalid_review(authenticate, store, payload):
    authenticate()
    response = client.post("/reviews", json=payload)
    assert response.status_code == 422
    store[0].collection.assert_not_called()


@pytest.mark.parametrize("rating", [1, 2, 3, 4, 5])
def test_rating_without_comment(authenticate, store, rating):
    authenticate()
    response = client.post("/reviews", json={"rating": rating})
    assert response.status_code == 201
    assert store[1].create.call_args.args[0]["comment"] is None


def test_support_text_trimmed(authenticate, store):
    authenticate()
    response = client.post("/support-requests", json={"subject": " Help ", "message": " Message "})
    assert response.status_code == 201
    record = store[1].create.call_args.args[0]
    assert record["subject"] == "Help"
    assert record["message"] == "Message"


@pytest.mark.parametrize("route,payload,collection,id_key", CASES)
def test_persistence_failure_is_sanitised(authenticate, store, route, payload, collection, id_key):
    authenticate()
    store[1].create.side_effect = ServiceUnavailable("synthetic internal details")
    response = client.post(route, json=payload)
    assert response.status_code == 503
    assert "synthetic internal details" not in response.text
