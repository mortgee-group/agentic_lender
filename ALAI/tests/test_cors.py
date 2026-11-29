# tests/test_cors.py
import importlib
import pytest
from fastapi.testclient import TestClient

import app.main


@pytest.fixture
def cors_client(monkeypatch):
    monkeypatch.setenv("ALWEB_ORIGIN", "https://web.example.org")
    importlib.reload(app.main)
    try:
        yield TestClient(app.main.app)
    finally:
        monkeypatch.delenv("ALWEB_ORIGIN", raising=False)
        importlib.reload(app.main)


def test_cors_allows_configured_origin(cors_client):
    resp = cors_client.options(
        "/api/v1/ml/predict/rf",
        headers={
            "Origin": "https://web.example.org",
            "Access-Control-Request-Method": "POST",
            "Access-Control-Request-Headers": "content-type",
        },
    )
    assert resp.status_code == 200
    assert resp.headers.get("access-control-allow-origin") == "https://web.example.org"


def test_cors_rejects_different_origin(cors_client):
    resp = cors_client.options(
        "/api/v1/ml/predict/rf",
        headers={
            "Origin": "https://other.example.org",
            "Access-Control-Request-Method": "POST",
            "Access-Control-Request-Headers": "content-type",
        },
    )
    assert "access-control-allow-origin" not in resp.headers
