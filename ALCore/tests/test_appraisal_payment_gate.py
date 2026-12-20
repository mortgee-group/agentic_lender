"""Existing assessment route must reject unpaid or unverifiable applications."""

from datetime import datetime, timezone
from types import SimpleNamespace
from unittest.mock import AsyncMock, Mock

import pytest
from fastapi.testclient import TestClient

from app import main, permissions
from app.auth import verify_firebase_token
from app.models import UserProfile, UserRole, LoanApplicationCreate
from app.payments import require_paid_appraisal
from fastapi import HTTPException


@pytest.mark.parametrize("role,uid,status,expected", [
    ("broker", "assigned", "UNPAID", 409),
    ("broker", "assigned", "PENDING", 409),
    ("broker", "assigned", "FAILED", 409),
    ("broker", "assigned", None, 409),
    ("underwriter", "staff", "UNPAID", 409),
    ("broker", "unassigned", "PAID", 403),
    ("borrower", "borrower", "PAID", 403),
    ("broker", "assigned", "PAID", 200),
    ("underwriter", "staff", "PAID", 200),
])
def test_assessment_gate(monkeypatch, role, uid, status, expected):
    profile = UserProfile(uid=uid, email="synthetic@example.com", role=UserRole(role))
    monkeypatch.setitem(main.app.dependency_overrides, verify_firebase_token, lambda: {"uid": uid})
    monkeypatch.setattr(permissions, "get_user_profile", lambda _: profile)
    application = SimpleNamespace(
        brokerId="assigned", borrowerId="borrower", lifecycleStatus="APPLIED",
        appraisalPaymentStatus=status, appraisalFeeAmountCents=5000,
        appraisalPaymentId="pi_test", appraisalPaidAt=datetime.now(timezone.utc),
        model_dump=lambda **_: {"property": {"county": "Cork"}},
    )
    monkeypatch.setattr(main, "get_application", lambda _: application)
    ai = AsyncMock(return_value={"predicted_value": 300000})
    save = Mock()
    monkeypatch.setattr(main, "assess_application", ai)
    monkeypatch.setattr(main, "save_valuation", save)

    response = TestClient(main.app).post("/applications/app-001/assess")
    assert response.status_code == expected
    if expected == 200:
        ai.assert_awaited_once()
        save.assert_called_once()
    else:
        ai.assert_not_awaited()
        save.assert_not_called()


@pytest.mark.parametrize("field,value", [
    ("appraisalPaymentId", None),
    ("appraisalPaymentId", "not-an-intent"),
    ("appraisalFeeAmountCents", 0),
    ("appraisalFeeAmountCents", True),
    ("appraisalPaidAt", None),
])
def test_incomplete_paid_marker_does_not_unlock_assessment(field, value):
    record = {
        "appraisalPaymentStatus": "PAID",
        "appraisalPaymentId": "pi_test",
        "appraisalFeeAmountCents": 5000,
        "appraisalPaidAt": datetime.now(timezone.utc),
    }
    record[field] = value
    with pytest.raises(HTTPException) as error:
        require_paid_appraisal(record)
    assert error.value.status_code == 409


def test_payment_fields_not_accepted_as_application_creation_fields():
    # The borrower request model cannot set server-owned fields.
    assert "appraisalPaymentStatus" not in LoanApplicationCreate.model_fields
    assert "appraisalPaymentId" not in LoanApplicationCreate.model_fields
    assert "appraisalPaidAt" not in LoanApplicationCreate.model_fields
    assert "appraisalFeeAmountCents" not in LoanApplicationCreate.model_fields
