from datetime import datetime, timezone
from unittest.mock import Mock

import pytest
from fastapi.testclient import TestClient
from google.api_core.exceptions import ServiceUnavailable

from app.auth import verify_firebase_token
from app.main import app
from app.models import UserProfile, UserRole


client = TestClient(app)
OWNER = "synthetic-borrower"
ID = "synthetic-record"
NOW = datetime.now(timezone.utc)
CASES = [
    ("/support-requests", "supportRequests", "requestId",
     {"subject": "Login issue", "message": "Need help", "status": "SUBMITTED"}),
    ("/reviews", "reviews", "reviewId", {"rating": 5, "comment": "Easy to use"}),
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
        app.dependency_overrides[verify_firebase_token] = lambda: {"uid": OWNER}
        profile = UserProfile(uid=OWNER, email="test@example.com", role=role)
        monkeypatch.setattr("app.permissions.get_user_profile", Mock(return_value=profile))
    return login


@pytest.fixture
def db(monkeypatch):
    database = Mock()
    monkeypatch.setattr("app.feedback.db", database)
    return database


def snapshot(fields, owner=OWNER, exists=True, record_id=ID):
    snap = Mock()
    snap.id = record_id
    snap.exists = exists
    snap.to_dict.return_value = {
        **fields,
        "borrowerId": owner,
        "createdAt": NOW,
        "internalMetadata": "must not leak",
    }
    return snap


@pytest.mark.parametrize("route,collection,id_key,fields", CASES)
def test_list_only_own_records(authenticate, db, route, collection, id_key, fields):
    authenticate()
    ref = db.collection.return_value
    query = ref.where.return_value
    query.limit.return_value.stream.return_value = [
        snapshot(fields), snapshot(fields, owner="other", record_id="foreign"),
    ]
    response = client.get(route, params={"limit": 10})
    assert response.status_code == 200
    assert len(response.json()) == 1
    item = response.json()[0]
    assert item[id_key] == ID
    assert all(item[key] == value for key, value in fields.items())
    assert set(item) == {id_key, "createdAt", *fields}
    db.collection.assert_called_once_with(collection)
    ref.where.assert_called_once()
    field_filter = ref.where.call_args.kwargs["filter"]
    assert field_filter.field_path == "borrowerId"
    assert field_filter.op_string == "=="
    assert field_filter.value == OWNER
    query.limit.assert_called_once_with(10)


@pytest.mark.parametrize("route,collection,id_key,fields", CASES)
def test_empty_list(authenticate, db, route, collection, id_key, fields):
    authenticate()
    db.collection.return_value.where.return_value.limit.return_value.stream.return_value = []
    response = client.get(route)
    assert response.status_code == 200
    assert response.json() == []
    db.collection.return_value.where.return_value.limit.assert_called_once_with(50)


@pytest.mark.parametrize("route,collection,id_key,fields", CASES)
def test_get_owned_record(authenticate, db, route, collection, id_key, fields):
    authenticate()
    ref = db.collection.return_value
    ref.document.return_value.get.return_value = snapshot(fields)
    response = client.get(f"{route}/{ID}")
    assert response.status_code == 200
    assert response.json()[id_key] == ID
    assert set(response.json()) == {id_key, "createdAt", *fields}
    assert all(response.json()[key] == value for key, value in fields.items())
    db.collection.assert_called_once_with(collection)
    ref.document.assert_called_once_with(ID)


@pytest.mark.parametrize("route,collection,id_key,fields", CASES)
@pytest.mark.parametrize("exists,owner", [(False, OWNER), (True, "other")])
def test_foreign_or_missing_record_hidden(authenticate, db, route, collection, id_key, fields, exists, owner):
    authenticate()
    db.collection.return_value.document.return_value.get.return_value = snapshot(
        fields, owner=owner, exists=exists
    )
    response = client.get(f"{route}/{ID}")
    assert response.status_code == 404
    assert response.json() == {"detail": "Feedback record not found"}


@pytest.mark.parametrize("route,collection,id_key,fields", CASES)
@pytest.mark.parametrize("suffix", ["", "/" + ID])
@pytest.mark.parametrize("role", [None, UserRole.BROKER, UserRole.UNDERWRITER])
def test_access_denied(authenticate, db, route, collection, id_key, fields, suffix, role):
    if role is not None:
        authenticate(role)
    response = client.get(route + suffix)
    assert response.status_code == (401 if role is None else 403)
    db.collection.assert_not_called()


@pytest.mark.parametrize("route,collection,id_key,fields", CASES)
@pytest.mark.parametrize("limit", [0, 101])
def test_invalid_limit(authenticate, db, route, collection, id_key, fields, limit):
    authenticate()
    response = client.get(route, params={"limit": limit})
    assert response.status_code == 422
    db.collection.assert_not_called()


@pytest.mark.parametrize("route,collection,id_key,fields", CASES)
@pytest.mark.parametrize("suffix", ["", "/" + ID])
def test_read_failure_sanitised(authenticate, db, route, collection, id_key, fields, suffix):
    authenticate()
    db.collection.side_effect = ServiceUnavailable("synthetic internal details")
    response = client.get(route + suffix)
    assert response.status_code == 503
    assert "synthetic internal details" not in response.text
