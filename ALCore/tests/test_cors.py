import pytest
from fastapi.testclient import TestClient

from app.main import app


client = TestClient(app)

STAGING_ORIGIN = "https://agentic-lender-8ad70.web.app"


@pytest.mark.parametrize(
    "origin",
    [
        "http://localhost:5173",
        "http://127.0.0.1:5173",
        STAGING_ORIGIN,
    ],
)
@pytest.mark.parametrize("method", ["GET", "POST", "PATCH"])
def test_approved_origin_preflight(origin, method):
    response = client.options(
        "/applications",
        headers={
            "Origin": origin,
            "Access-Control-Request-Method": method,
            "Access-Control-Request-Headers": "authorization,content-type",
        },
    )

    assert response.status_code == 200
    assert response.headers["access-control-allow-origin"] == origin
    assert "authorization" in response.headers[
        "access-control-allow-headers"
    ].lower()


@pytest.mark.parametrize(
    "origin",
    [
        "https://example.com",
        "https://unapproved-preview.web.app",
        "https://agentic-lender-8ad70.web.app.example.com",
    ],
)
def test_unapproved_origin_preflight(origin):
    response = client.options(
        "/applications",
        headers={
            "Origin": origin,
            "Access-Control-Request-Method": "GET",
            "Access-Control-Request-Headers": "authorization",
        },
    )

    assert response.status_code == 400
    assert "access-control-allow-origin" not in response.headers


def test_staging_authenticated_request(monkeypatch):
    monkeypatch.setattr(
        "app.auth.auth.verify_id_token",
        lambda token: {"uid": "synthetic-staging-user"},
    )

    response = client.get(
        "/auth/me",
        headers={
            "Origin": STAGING_ORIGIN,
            "Authorization": "Bearer synthetic-test-token",
        },
    )

    assert response.status_code == 200
    assert response.json()["uid"] == "synthetic-staging-user"
    assert response.headers["access-control-allow-origin"] == STAGING_ORIGIN


def test_staging_origin_still_requires_authentication():
    response = client.get(
        "/auth/me",
        headers={"Origin": STAGING_ORIGIN},
    )

    assert response.status_code == 401


def test_unapproved_origin_has_no_cors_access():
    response = client.get(
        "/health",
        headers={"Origin": "https://example.com"},
    )

    assert "access-control-allow-origin" not in response.headers