"""Mocked Firestore tests for funding and post-funding closure."""

from datetime import datetime, timezone
from unittest.mock import MagicMock

import pytest
from fastapi import HTTPException

from app import applications


APP_ID = "APP-001"
STAFF_ID = "underwriter-123"


@pytest.fixture
def records(monkeypatch):
    application = {
        "lifecycleStatus": "UNDERWRITER_APPROVED",
        "underwriterDecision": "APPROVED",
        "approvedLoanAmount": 250000.25,
        "requestedLoanAmount": 260000,
        "aiDecisionId": "decision-1",
        "valuationId": "valuation-1",
        "decidedBy": "original-underwriter",
    }
    token = {
        "applicationId": APP_ID,
        "status": "COMPLETED",
        "tokenId": 1,
        "chainId": 31337,
        "contractAddress": "0x" + "11" * 20,
        "transactionHash": "0x" + "22" * 32,
        "auditHash": "0x" + "33" * 32,
        "auditEvidenceVersion": 1,
        "tokenCommitment": {"principalCents": 25000025},
    }
    db = MagicMock()
    application_ref = MagicMock()
    token_ref = MagicMock()
    db.collection.side_effect = {
        "applications": MagicMock(document=MagicMock(return_value=application_ref)),
        "loanTokenizations": MagicMock(document=MagicMock(return_value=token_ref)),
    }.__getitem__
    application_ref.get.return_value.exists = True
    application_ref.get.return_value.to_dict.side_effect = lambda: dict(application)
    token_ref.get.return_value.exists = True
    token_ref.get.return_value.to_dict.side_effect = lambda: dict(token)
    transaction = db.transaction.return_value

    def update(ref, updates):
        assert ref is application_ref
        application.update(updates)

    transaction.update.side_effect = update
    monkeypatch.setattr(applications, "db", db)
    monkeypatch.setattr(applications.firestore, "transactional", lambda fn: fn)
    return application, token, application_ref, token_ref, transaction


def test_fund_and_close_preserve_original_evidence(records):
    application, token, application_ref, token_ref, transaction = records
    original = dict(application)
    original_token = dict(token)
    result = applications.fund_application(APP_ID, STAFF_ID)
    assert result["applicationId"] == APP_ID
    assert result["lifecycleStatus"] == "FUNDED"
    assert result["fundedAmount"] == original["approvedLoanAmount"]
    assert result["fundedBy"] == STAFF_ID
    assert result["fundingMode"] == "SIMULATED"
    assert result["fundedAt"].tzinfo == timezone.utc
    assert result["updatedAt"] == result["fundedAt"]
    application_ref.get.assert_called_once_with(transaction=transaction)
    token_ref.get.assert_called_once_with(transaction=transaction)
    assert transaction.update.call_args.args[0] is application_ref
    assert set(transaction.update.call_args.args[1]) == {
        "lifecycleStatus", "fundedAmount", "fundedAt", "fundedBy",
        "fundingMode", "updatedAt",
    }
    transaction.update.reset_mock()

    with pytest.raises(HTTPException) as exc:
        applications.fund_application(APP_ID, STAFF_ID)
    assert exc.value.status_code == 409
    transaction.update.assert_not_called()

    closed = applications.close_funded_application(APP_ID, "closer-123")
    assert closed["lifecycleStatus"] == "CLOSED"
    assert closed["closedBy"] == "closer-123"
    assert closed["closureReason"] == "SIMULATED_SETTLEMENT"
    assert closed["closedAt"].tzinfo == timezone.utc
    assert closed["updatedAt"] == closed["closedAt"]
    assert set(transaction.update.call_args.args[1]) == {
        "lifecycleStatus", "closedAt", "closedBy", "closureReason", "updatedAt",
    }
    for key in original.keys() - {"lifecycleStatus", "updatedAt"}:
        assert application[key] == original[key]
    assert application["fundedAt"] == result["fundedAt"]
    assert application["fundedAmount"] == result["fundedAmount"]
    assert token == original_token
    transaction.set.assert_not_called()
    transaction.update.reset_mock()
    with pytest.raises(HTTPException) as exc:
        applications.close_funded_application(APP_ID, STAFF_ID)
    assert exc.value.status_code == 409
    transaction.update.assert_not_called()


@pytest.mark.parametrize("operation", ["fund_application", "close_funded_application"])
def test_missing_application(records, operation):
    _, _, ref, _, transaction = records
    ref.get.return_value.exists = False
    with pytest.raises(HTTPException) as exc:
        getattr(applications, operation)(APP_ID, STAFF_ID)
    assert exc.value.status_code == 404
    transaction.update.assert_not_called()


@pytest.mark.parametrize("status", ["APPLIED", "AI_DELIBERATED", "FUNDED", "CLOSED"])
def test_funding_rejects_wrong_state(records, status):
    application, _, _, _, transaction = records
    application["lifecycleStatus"] = status
    with pytest.raises(HTTPException) as exc:
        applications.fund_application(APP_ID, STAFF_ID)
    assert exc.value.status_code == 409
    transaction.update.assert_not_called()


@pytest.mark.parametrize("status", ["APPLIED", "AI_DELIBERATED", "UNDERWRITER_APPROVED", "CLOSED"])
def test_closure_rejects_wrong_state(records, status):
    application, _, _, _, transaction = records
    application.update(lifecycleStatus=status, fundingMode="SIMULATED", fundedAt=datetime.now(timezone.utc))
    with pytest.raises(HTTPException) as exc:
        applications.close_funded_application(APP_ID, STAFF_ID)
    assert exc.value.status_code == 409
    transaction.update.assert_not_called()


@pytest.mark.parametrize("decision", [None, "REJECTED"])
def test_funding_requires_human_approval(records, decision):
    application, _, _, _, transaction = records
    application["underwriterDecision"] = decision
    with pytest.raises(HTTPException) as exc:
        applications.fund_application(APP_ID, STAFF_ID)
    assert exc.value.status_code == 409
    transaction.update.assert_not_called()


@pytest.mark.parametrize("amount", [None, True, "250000", 0, -1, float("nan"), float("inf"), 100.001])
def test_invalid_approved_amount(records, amount):
    application, _, _, _, transaction = records
    application["approvedLoanAmount"] = amount
    with pytest.raises(HTTPException) as exc:
        applications.fund_application(APP_ID, STAFF_ID)
    assert exc.value.status_code == 409
    transaction.update.assert_not_called()


def test_missing_tokenization(records):
    _, _, _, token_ref, transaction = records
    token_ref.get.return_value.exists = False
    with pytest.raises(HTTPException) as exc:
        applications.fund_application(APP_ID, STAFF_ID)
    assert exc.value.status_code == 409
    transaction.update.assert_not_called()


@pytest.mark.parametrize("field,value", [
    ("status", "PENDING"), ("status", "UNCONFIRMED"),
    ("applicationId", "OTHER-APP"), ("tokenId", None), ("tokenId", True),
    ("tokenId", -1), ("chainId", 0), ("transactionHash", ""),
    ("contractAddress", None), ("auditHash", None),
    ("tokenCommitment", None), ("tokenCommitment", {"principalCents": 123}),
    ("tokenCommitment", {"principalCents": "25000025"}),
])
def test_inconsistent_tokenization(records, field, value):
    _, token, _, _, transaction = records
    token[field] = value
    with pytest.raises(HTTPException) as exc:
        applications.fund_application(APP_ID, STAFF_ID)
    assert exc.value.status_code == 409
    transaction.update.assert_not_called()


def test_legacy_completed_tokenization_can_be_funded(records):
    _, token, _, _, _ = records
    token.pop("auditEvidenceVersion")
    token.pop("tokenCommitment")
    assert applications.fund_application(APP_ID, STAFF_ID)["lifecycleStatus"] == "FUNDED"


@pytest.mark.parametrize("field,value", [
    ("fundedAt", datetime.now(timezone.utc)), ("fundedAmount", 250000),
    ("fundedBy", "other-user"), ("fundingMode", "SIMULATED"),
])
def test_existing_funding_metadata_prevents_repeat(records, field, value):
    application, _, _, _, transaction = records
    application[field] = value
    with pytest.raises(HTTPException) as exc:
        applications.fund_application(APP_ID, STAFF_ID)
    assert exc.value.status_code == 409
    transaction.update.assert_not_called()


@pytest.mark.parametrize("field,value", [
    ("underwriterDecision", "REJECTED"), ("fundingMode", None),
    ("fundedAt", None), ("closedAt", datetime.now(timezone.utc)),
])
def test_inconsistent_funded_record_cannot_close(records, field, value):
    application, _, _, _, transaction = records
    application.update(lifecycleStatus="FUNDED", fundingMode="SIMULATED", fundedAt=datetime.now(timezone.utc))
    application[field] = value
    with pytest.raises(HTTPException) as exc:
        applications.close_funded_application(APP_ID, STAFF_ID)
    assert exc.value.status_code == 409
    transaction.update.assert_not_called()
