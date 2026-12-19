"""Collateral projection, access control and read-only persistence tests."""
from types import SimpleNamespace
from unittest.mock import Mock, MagicMock

import pytest
from fastapi.testclient import TestClient

from app import applications, main
from app.auth import verify_firebase_token
from app.models import UserRole, UserProfile
from app.collateral import collateral_projection, assessment_metrics


def test_projection_of_legacy_valuation():
    result = collateral_projection("app", "val", {"valuationPrediction": 300000})
    assert result["predicted_value"] == 300000
    assert result["dti"] is None
    assert result["stress_tested_repayment"] is None


def test_metrics_are_numeric_and_whitelisted():
    assert assessment_metrics({
        "dti": 0.0, "ltv": float("nan"), "stress_test_rate": 4.65,
        "max_borrowing_capacity": True, "unexpected": "private",
    }) == {"dti": 0.0, "stress_test_rate": 4.65}
    assert collateral_projection("app", "val", {"valuationPrediction": -1})["predicted_value"] is None


@pytest.mark.parametrize("record, expected", [
    ({"applicationId": "app", "valuationPrediction": 250000,
      "assessmentMetrics": {"dti": 31, "stress_tested_repayment": 1500}}, 250000),
    ({"applicationId": "another", "valuationPrediction": 500000}, None),
])
def test_read_exact_referenced_valuation(monkeypatch, record, expected):
    db = MagicMock()
    document = db.collection.return_value.document.return_value
    document.get.return_value.exists = True
    document.get.return_value.to_dict.return_value = record
    monkeypatch.setattr(applications, "db", db)
    result = applications.get_collateral_assessment("app", "val")
    if expected is None:
        assert result is None
    else:
        assert result["predicted_value"] == expected
        assert result["dti"] == 31
        assert result["stress_tested_repayment"] == 1500
    db.collection.assert_called_once_with("valuations")
    db.collection.return_value.document.assert_called_once_with("val")
    document.set.assert_not_called()
    document.update.assert_not_called()


@pytest.mark.parametrize("valuation_id", [None, "", "nested/path", ".."])
def test_missing_or_invalid_reference_does_not_query(monkeypatch, valuation_id):
    db = Mock()
    monkeypatch.setattr(applications, "db", db)
    assert applications.get_collateral_assessment("app", valuation_id) is None
    db.collection.assert_not_called()


@pytest.mark.parametrize("role, uid, status", [
    (UserRole.BROKER, "assigned", 200),
    (UserRole.BROKER, "other", 403),
    (UserRole.UNDERWRITER, "staff", 200),
    (UserRole.BORROWER, "borrower", 403),
])
def test_endpoint_authorisation(monkeypatch, role, uid, status):
    from app import permissions
    app = main.app
    profile = UserProfile(uid=uid, email="test@example.com", role=role, display_name="Test")
    app.dependency_overrides[verify_firebase_token] = lambda: {"uid": uid}
    monkeypatch.setattr(permissions, "get_user_profile", lambda _: profile)
    monkeypatch.setattr(main, "get_application",
                        lambda _: SimpleNamespace(brokerId="assigned", borrowerId="borrower", valuationId="val"))
    read = Mock(return_value=collateral_projection("app", "val", {"valuationPrediction": 325000}))
    monkeypatch.setattr(main, "get_collateral_assessment", read)
    try:
        response = TestClient(app).get("/applications/app/collateral-assessment")
        assert response.status_code == status
        if status == 200:
            assert response.json()["predicted_value"] == 325000
            read.assert_called_once_with("app", "val")
        else:
            read.assert_not_called()
    finally:
        app.dependency_overrides.clear()


def test_endpoint_missing_evidence(monkeypatch):
    from app import permissions
    app = main.app
    profile = UserProfile(uid="staff", email="test@example.com",
                          role=UserRole.UNDERWRITER, display_name="Test")
    app.dependency_overrides[verify_firebase_token] = lambda: {"uid": "staff"}
    monkeypatch.setattr(permissions, "get_user_profile", lambda _: profile)
    monkeypatch.setattr(main, "get_application", lambda _: SimpleNamespace(valuationId=None))
    monkeypatch.setattr(main, "get_collateral_assessment", Mock(return_value=None))
    try:
        assert TestClient(app).get("/applications/app/collateral-assessment").status_code == 404
    finally:
        app.dependency_overrides.clear()
