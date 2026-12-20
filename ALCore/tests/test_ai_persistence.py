"""
Tests for transactional AI decision and valuation persistence.

External Firestore operations are mocked while the actual
persistence and lifecycle validation logic is exercised.
"""

from copy import deepcopy
from datetime import datetime, timezone
from unittest.mock import MagicMock

import pytest

from fastapi import HTTPException

from app.applications import (
    save_ai_decision,
    save_valuation,
)


APPLICATION_ID = "APP-001"


@pytest.fixture
def decision_data():
    """Representative AL-AI underwriting response."""

    return {
        "decision": "APPROVE",
        "credit_memo": "Applicant meets lending criteria.",
        "agent_trails": "Affordability and valuation checks passed.",
        "agent_outputs": {
            "affordability": {
                "status": "PASS",
            },
        },
        "estimatedLTV": 80.0,
        "DTI": 25.0,
        "approvalLikelihood": "High",
        "riskTier": "Tier 1",
    }


@pytest.fixture
def property_data():
    """Representative property information."""

    return {
        "county": "Kildare",
        "floor_area": 120,
        "bedrooms": 3,
    }


@pytest.fixture
def assessment_data():
    """Representative AL-AI property assessment."""

    return {
        "predicted_value": 350000,
        "ltv": 80.0,
        "dti": 25.0,
    }


@pytest.fixture
def firestore_environment(monkeypatch):
    """
    Provide mocked Firestore references and transaction execution.

    The transaction decorator is replaced with a direct function
    invocation so that the persistence callback can be tested
    without connecting to Firestore.

    Actual transaction conflict handling must also be tested
    against the Firestore emulator.
    """

    mock_db = MagicMock()

    transaction = mock_db.transaction.return_value

    application_ref = MagicMock()
    decision_ref = MagicMock()
    valuation_ref = MagicMock()

    decision_ref.id = "decision-123"
    valuation_ref.id = "valuation-123"

    application_collection = MagicMock()
    decision_collection = MagicMock()
    valuation_collection = MagicMock()

    application_collection.document.return_value = (
        application_ref
    )

    decision_collection.document.return_value = (
        decision_ref
    )

    valuation_collection.document.return_value = (
        valuation_ref
    )

    snapshot = MagicMock()
    snapshot.exists = True

    application_state = {
        "lifecycleStatus": "APPLIED",
        "appraisalPaymentStatus": "PAID",
        "appraisalFeeAmountCents": 5000,
        "appraisalPaymentId": "pi_test_assessment",
        "appraisalPaidAt": datetime.now(timezone.utc),
    }

    snapshot.to_dict.side_effect = (
        lambda: deepcopy(application_state)
    )

    application_ref.get.return_value = snapshot

    def get_collection(name):
        collections = {
            "applications": application_collection,
            "aiDecisions": decision_collection,
            "valuations": valuation_collection,
        }

        if name not in collections:
            raise AssertionError(
                f"Unexpected collection: {name}"
            )

        return collections[name]

    mock_db.collection.side_effect = get_collection

    monkeypatch.setattr(
        "app.applications.db",
        mock_db,
    )

    # Execute the real transactional callback directly.
    monkeypatch.setattr(
        "app.applications.firestore.transactional",
        lambda function: function,
    )

    return {
        "db": mock_db,
        "transaction": transaction,
        "snapshot": snapshot,
        "application_state": application_state,
        "application_ref": application_ref,
        "decision_ref": decision_ref,
        "valuation_ref": valuation_ref,
        "application_collection": application_collection,
        "decision_collection": decision_collection,
        "valuation_collection": valuation_collection,
    }


# ---------------------------------------------------------
# Successful AI decision persistence
# ---------------------------------------------------------


def test_save_ai_decision_creates_decision_document(
    firestore_environment,
    decision_data,
):
    env = firestore_environment

    decision_id = save_ai_decision(
        APPLICATION_ID,
        decision_data,
    )

    assert decision_id == "decision-123"

    transaction = env["transaction"]

    # Validate the application state inside the transaction.
    env["application_ref"].get.assert_called_once_with(
        transaction=transaction,
    )

    transaction.set.assert_called_once()

    saved_record = transaction.set.call_args.args[1]

    assert saved_record["applicationId"] == APPLICATION_ID

    assert saved_record["finalLendingDecision"] == "APPROVE"

    assert saved_record["creditMemorandum"] == (
        "Applicant meets lending criteria."
    )

    assert saved_record["aiResponse"] == decision_data

    assert "createdAt" in saved_record

    transaction.update.assert_called_once()

    updated_fields = transaction.update.call_args.args[1]

    assert updated_fields["estimatedLTV"] == 80.0
    assert updated_fields["DTI"] == 25.0
    assert updated_fields["approvalLikelihood"] == "High"
    assert updated_fields["riskTier"] == "Tier 1"

    assert updated_fields["lifecycleStatus"] == (
        "AI_DELIBERATED"
    )

    assert updated_fields["aiDecisionId"] == decision_id

    assert "updatedAt" in updated_fields

    # Verify correct Firestore document references.
    env["decision_collection"].document.assert_called_once_with()

    env["application_collection"].document.assert_called_once_with(
        APPLICATION_ID
    )

    transaction.set.assert_called_once_with(
        env["decision_ref"],
        saved_record,
    )

    transaction.update.assert_called_once_with(
        env["application_ref"],
        updated_fields,
    )

    env["db"].transaction.assert_called_once()

    # AI decision persistence must no longer use batches.
    env["db"].batch.assert_not_called()


# ---------------------------------------------------------
# Successful valuation persistence
# ---------------------------------------------------------


def test_save_valuation_creates_valuation_document(
    firestore_environment,
    property_data,
    assessment_data,
):
    env = firestore_environment

    valuation_id = save_valuation(
        APPLICATION_ID,
        property_data,
        assessment_data,
    )

    assert valuation_id == "valuation-123"

    transaction = env["transaction"]

    env["application_ref"].get.assert_called_once_with(
        transaction=transaction,
    )

    transaction.set.assert_called_once()

    saved_record = transaction.set.call_args.args[1]

    assert saved_record["applicationId"] == APPLICATION_ID

    assert saved_record["valuationPrediction"] == 350000

    assert saved_record["valuationData"] == property_data

    assert saved_record["assessmentMetrics"] == {"ltv": 80.0, "dti": 25.0}

    assert "createdAt" in saved_record

    transaction.set.assert_called_once_with(
        env["valuation_ref"],
        saved_record,
    )

    transaction.update.assert_called_once()

    updated_fields = transaction.update.call_args.args[1]

    assert updated_fields["valuationId"] == valuation_id

    assert "updatedAt" in updated_fields

    transaction.update.assert_called_once_with(
        env["application_ref"],
        updated_fields,
    )

    # The valuation must not be written independently
    # of its application reference.
    env["valuation_ref"].set.assert_not_called()


# ---------------------------------------------------------
# Missing applications
# ---------------------------------------------------------


def test_ai_decision_rejects_nonexistent_application(
    firestore_environment,
    decision_data,
):
    env = firestore_environment

    env["snapshot"].exists = False

    with pytest.raises(HTTPException) as error:
        save_ai_decision(
            APPLICATION_ID,
            decision_data,
        )

    assert error.value.status_code == 404

    assert error.value.detail == "Application not found"

    env["transaction"].set.assert_not_called()
    env["transaction"].update.assert_not_called()


def test_valuation_rejects_nonexistent_application(
    firestore_environment,
    property_data,
    assessment_data,
):
    env = firestore_environment

    env["snapshot"].exists = False

    with pytest.raises(HTTPException) as error:
        save_valuation(
            APPLICATION_ID,
            property_data,
            assessment_data,
        )

    assert error.value.status_code == 404

    assert error.value.detail == "Application not found"

    env["transaction"].set.assert_not_called()
    env["transaction"].update.assert_not_called()


# ---------------------------------------------------------
# AI decision lifecycle protection
# ---------------------------------------------------------


@pytest.mark.parametrize(
    "lifecycle_status",
    [
        "AI_DELIBERATED",
        "UNDERWRITER_APPROVED",
        "FUNDED",
        "CLOSED",
    ],
)
def test_ai_decision_rejects_invalid_lifecycle(
    lifecycle_status,
    firestore_environment,
    decision_data,
):
    env = firestore_environment

    env["application_state"]["lifecycleStatus"] = (
        lifecycle_status
    )

    with pytest.raises(HTTPException) as error:
        save_ai_decision(
            APPLICATION_ID,
            decision_data,
        )

    assert error.value.status_code == 409

    assert error.value.detail == (
        "AI underwriting has already been completed "
        "or is no longer allowed"
    )

    env["transaction"].set.assert_not_called()
    env["transaction"].update.assert_not_called()


# ---------------------------------------------------------
# Valuation lifecycle protection
# ---------------------------------------------------------


@pytest.mark.parametrize(
    "lifecycle_status",
    [
        "AI_DELIBERATED",
        "UNDERWRITER_APPROVED",
        "FUNDED",
        "CLOSED",
    ],
)
def test_valuation_rejects_invalid_lifecycle(
    lifecycle_status,
    firestore_environment,
    property_data,
    assessment_data,
):
    env = firestore_environment

    env["application_state"]["lifecycleStatus"] = (
        lifecycle_status
    )

    with pytest.raises(HTTPException) as error:
        save_valuation(
            APPLICATION_ID,
            property_data,
            assessment_data,
        )

    assert error.value.status_code == 409

    assert error.value.detail == (
        "Property assessment is no longer allowed "
        "for this application"
    )

    env["transaction"].set.assert_not_called()
    env["transaction"].update.assert_not_called()


# ---------------------------------------------------------
# Duplicate decision protection
# ---------------------------------------------------------


def test_second_ai_decision_is_rejected_after_lifecycle_update(
    firestore_environment,
    decision_data,
):
    """
    Simulate the persisted lifecycle transition after the first
    AI decision.

    A subsequent persistence attempt must not overwrite it.
    """

    env = firestore_environment

    def apply_update(reference, updates):
        env["application_state"].update(updates)

    env["transaction"].update.side_effect = apply_update

    first_decision_id = save_ai_decision(
        APPLICATION_ID,
        decision_data,
    )

    assert first_decision_id == "decision-123"

    assert (
        env["application_state"]["lifecycleStatus"]
        == "AI_DELIBERATED"
    )

    with pytest.raises(HTTPException) as error:
        save_ai_decision(
            APPLICATION_ID,
            decision_data,
        )

    assert error.value.status_code == 409

    # Only the original decision was written.
    env["transaction"].set.assert_called_once()
    env["transaction"].update.assert_called_once()


def test_valuation_cannot_be_saved_after_ai_decision(
    firestore_environment,
    decision_data,
    property_data,
    assessment_data,
):
    """
    Simulate an assessment completing after underwriting
    has already persisted its final decision.
    """

    env = firestore_environment

    def apply_update(reference, updates):
        env["application_state"].update(updates)

    env["transaction"].update.side_effect = apply_update

    save_ai_decision(
        APPLICATION_ID,
        decision_data,
    )

    with pytest.raises(HTTPException) as error:
        save_valuation(
            APPLICATION_ID,
            property_data,
            assessment_data,
        )

    assert error.value.status_code == 409

    # The only write must belong to the original AI decision.
    env["transaction"].set.assert_called_once()
    env["transaction"].update.assert_called_once()

    assert (
        env["transaction"].set.call_args.args[0]
        == env["decision_ref"]
    )


@pytest.mark.parametrize("payment_status", ["UNPAID", "PENDING", "FAILED", None])
def test_valuation_rechecks_appraisal_payment(
    firestore_environment, property_data, assessment_data, payment_status
):
    env = firestore_environment
    if payment_status is None:
        env["application_state"].pop("appraisalPaymentStatus")
    else:
        env["application_state"]["appraisalPaymentStatus"] = payment_status

    with pytest.raises(HTTPException) as error:
        save_valuation(APPLICATION_ID, property_data, assessment_data)

    assert error.value.status_code == 409
    assert error.value.detail == "Appraisal fee payment is required before assessment"
    env["transaction"].set.assert_not_called()
    env["transaction"].update.assert_not_called()
