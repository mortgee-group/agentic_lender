"""
Tests for exact mortgage audit evidence retrieval.

Firestore operations are mocked while document selection,
ownership validation and legacy compatibility remain active.
"""

from unittest.mock import MagicMock

import pytest

from app.evidence import (
    AuditEvidence,
    AuditEvidenceAmbiguous,
    AuditEvidenceMismatch,
    AuditEvidenceNotFound,
    find_unique_evidence_document,
    get_evidence_document,
    resolve_audit_evidence,
    resolve_evidence_document,
    validate_document_id,
)


APPLICATION_ID = "APP-001"
DECISION_ID = "decision-123"
VALUATION_ID = "valuation-123"


@pytest.fixture
def evidence_environment(monkeypatch):
    """Provide representative Firestore lending evidence."""

    mock_db = MagicMock()

    decision_record = {
        "applicationId": APPLICATION_ID,
        "aiResponse": {
            "decision": "APPROVE",
            "credit_memo": "Mortgage meets lending criteria",
        },
    }

    valuation_record = {
        "applicationId": APPLICATION_ID,
        "valuationPrediction": 350000,
        "valuationData": {
            "county": "Kilkenny",
            "floor_area": 120,
        },
    }

    decision_snapshot = MagicMock()
    decision_snapshot.id = DECISION_ID
    decision_snapshot.exists = True
    decision_snapshot.to_dict.return_value = decision_record

    valuation_snapshot = MagicMock()
    valuation_snapshot.id = VALUATION_ID
    valuation_snapshot.exists = True
    valuation_snapshot.to_dict.return_value = valuation_record

    decisions = MagicMock()
    valuations = MagicMock()

    decisions.document.return_value.get.return_value = (
        decision_snapshot
    )

    valuations.document.return_value.get.return_value = (
        valuation_snapshot
    )

    decisions.where.return_value.limit.return_value.stream.return_value = [
        decision_snapshot
    ]

    valuations.where.return_value.limit.return_value.stream.return_value = [
        valuation_snapshot
    ]

    collections = {
        "aiDecisions": decisions,
        "valuations": valuations,
    }

    mock_db.collection.side_effect = (
        lambda name: collections[name]
    )

    monkeypatch.setattr(
        "app.evidence.db",
        mock_db,
    )

    return {
        "db": mock_db,
        "decisions": decisions,
        "valuations": valuations,
        "decision_snapshot": decision_snapshot,
        "valuation_snapshot": valuation_snapshot,
        "decision_record": decision_record,
        "valuation_record": valuation_record,
    }


# ---------------------------------------------------------
# Exact evidence retrieval
# ---------------------------------------------------------


def test_resolve_exact_audit_evidence(
    evidence_environment,
):
    env = evidence_environment

    result = resolve_audit_evidence(
        APPLICATION_ID,
        DECISION_ID,
        VALUATION_ID,
    )

    assert isinstance(result, AuditEvidence)

    assert result.ai_decision_id == DECISION_ID
    assert result.valuation_id == VALUATION_ID

    assert (
        result.ai_decision
        == env["decision_record"]["aiResponse"]
    )

    assert (
        result.valuation
        == env["valuation_record"]
    )

    env["decisions"].document.assert_called_once_with(
        DECISION_ID
    )

    env["valuations"].document.assert_called_once_with(
        VALUATION_ID
    )

    # Exact references must not use application-level queries.
    env["decisions"].where.assert_not_called()
    env["valuations"].where.assert_not_called()


def test_exact_reference_takes_precedence_over_query(
    evidence_environment,
):
    env = evidence_environment

    env["valuations"].where.return_value.limit.return_value.stream.return_value = [
        env["valuation_snapshot"],
        MagicMock(),
    ]

    result = resolve_audit_evidence(
        APPLICATION_ID,
        DECISION_ID,
        VALUATION_ID,
    )

    assert result.valuation_id == VALUATION_ID

    env["valuations"].where.assert_not_called()


# ---------------------------------------------------------
# Legacy evidence retrieval
# ---------------------------------------------------------


def test_resolve_unique_legacy_evidence(
    evidence_environment,
):
    env = evidence_environment

    result = resolve_audit_evidence(
        APPLICATION_ID
    )

    assert result.ai_decision_id == DECISION_ID
    assert result.valuation_id == VALUATION_ID

    env["decisions"].document.assert_not_called()
    env["valuations"].document.assert_not_called()

    env["decisions"].where.return_value.limit.assert_called_once_with(
        2
    )

    env["valuations"].where.return_value.limit.assert_called_once_with(
        2
    )


def test_resolve_partial_evidence_references(
    evidence_environment,
):
    env = evidence_environment

    result = resolve_audit_evidence(
        APPLICATION_ID,
        ai_decision_id=DECISION_ID,
    )

    assert result.ai_decision_id == DECISION_ID
    assert result.valuation_id == VALUATION_ID

    env["decisions"].document.assert_called_once_with(
        DECISION_ID
    )

    env["decisions"].where.assert_not_called()

    env["valuations"].where.assert_called_once()


# ---------------------------------------------------------
# Missing evidence
# ---------------------------------------------------------


@pytest.mark.parametrize(
    "collection,document_id,snapshot_name",
    [
        (
            "aiDecisions",
            DECISION_ID,
            "decision_snapshot",
        ),
        (
            "valuations",
            VALUATION_ID,
            "valuation_snapshot",
        ),
    ],
)
def test_missing_referenced_evidence_is_rejected(
    collection,
    document_id,
    snapshot_name,
    evidence_environment,
):
    evidence_environment[snapshot_name].exists = False

    with pytest.raises(AuditEvidenceNotFound):
        get_evidence_document(
            collection,
            document_id,
            APPLICATION_ID,
        )


@pytest.mark.parametrize(
    "collection,environment_key",
    [
        ("aiDecisions", "decisions"),
        ("valuations", "valuations"),
    ],
)
def test_missing_legacy_evidence_is_rejected(
    collection,
    environment_key,
    evidence_environment,
):
    evidence_environment[
        environment_key
    ].where.return_value.limit.return_value.stream.return_value = []

    with pytest.raises(AuditEvidenceNotFound):
        find_unique_evidence_document(
            collection,
            APPLICATION_ID,
        )


# ---------------------------------------------------------
# Ambiguous evidence
# ---------------------------------------------------------


@pytest.mark.parametrize(
    "collection,environment_key,snapshot_name",
    [
        (
            "aiDecisions",
            "decisions",
            "decision_snapshot",
        ),
        (
            "valuations",
            "valuations",
            "valuation_snapshot",
        ),
    ],
)
def test_ambiguous_legacy_evidence_is_rejected(
    collection,
    environment_key,
    snapshot_name,
    evidence_environment,
):
    env = evidence_environment

    env[
        environment_key
    ].where.return_value.limit.return_value.stream.return_value = [
        env[snapshot_name],
        MagicMock(),
    ]

    with pytest.raises(AuditEvidenceAmbiguous):
        find_unique_evidence_document(
            collection,
            APPLICATION_ID,
        )


# ---------------------------------------------------------
# Evidence ownership validation
# ---------------------------------------------------------


@pytest.mark.parametrize(
    "collection,document_id,record_name",
    [
        (
            "aiDecisions",
            DECISION_ID,
            "decision_record",
        ),
        (
            "valuations",
            VALUATION_ID,
            "valuation_record",
        ),
    ],
)
def test_evidence_from_another_application_is_rejected(
    collection,
    document_id,
    record_name,
    evidence_environment,
):
    evidence_environment[record_name]["applicationId"] = (
        "OTHER-APPLICATION"
    )

    with pytest.raises(AuditEvidenceMismatch):
        get_evidence_document(
            collection,
            document_id,
            APPLICATION_ID,
        )


def test_invalid_legacy_evidence_ownership_is_rejected(
    evidence_environment,
):
    evidence_environment[
        "valuation_record"
    ]["applicationId"] = "OTHER-APPLICATION"

    with pytest.raises(AuditEvidenceMismatch):
        find_unique_evidence_document(
            "valuations",
            APPLICATION_ID,
        )


# ---------------------------------------------------------
# Evidence content validation
# ---------------------------------------------------------


@pytest.mark.parametrize(
    "invalid_decision",
    [
        None,
        {},
        {"decision": "APPROVE"},
        {"credit_memo": ""},
    ],
)
def test_missing_credit_memorandum_is_rejected(
    invalid_decision,
    evidence_environment,
):
    evidence_environment[
        "decision_record"
    ]["aiResponse"] = invalid_decision

    with pytest.raises(
        AuditEvidenceNotFound,
        match="AI credit memorandum is missing",
    ):
        resolve_audit_evidence(
            APPLICATION_ID,
            DECISION_ID,
            VALUATION_ID,
        )


@pytest.mark.parametrize(
    "invalid_prediction",
    [None, 0],
)
def test_missing_valuation_prediction_is_rejected(
    invalid_prediction,
    evidence_environment,
):
    evidence_environment[
        "valuation_record"
    ]["valuationPrediction"] = invalid_prediction

    with pytest.raises(
        AuditEvidenceNotFound,
        match="Property valuation is missing",
    ):
        resolve_audit_evidence(
            APPLICATION_ID,
            DECISION_ID,
            VALUATION_ID,
        )


# ---------------------------------------------------------
# Invalid document references
# ---------------------------------------------------------


@pytest.mark.parametrize(
    "invalid_id",
    [
        None,
        "",
        "   ",
        "document/another-document",
        ".",
        "..",
        123,
    ],
)
def test_invalid_document_identifiers_are_rejected(
    invalid_id,
):
    with pytest.raises(AuditEvidenceMismatch):
        validate_document_id(invalid_id)


def test_missing_exact_reference_does_not_fall_back(
    evidence_environment,
):
    """
    A missing explicit reference must not silently select
    another document belonging to the same application.
    """

    env = evidence_environment

    env["valuation_snapshot"].exists = False

    with pytest.raises(AuditEvidenceNotFound):
        resolve_evidence_document(
            "valuations",
            APPLICATION_ID,
            VALUATION_ID,
        )

    env["valuations"].where.assert_not_called()


# ---------------------------------------------------------
# Read-only operation
# ---------------------------------------------------------


def test_evidence_retrieval_does_not_modify_firestore(
    evidence_environment,
):
    env = evidence_environment

    resolve_audit_evidence(
        APPLICATION_ID,
        DECISION_ID,
        VALUATION_ID,
    )

    decision_ref = env["decisions"].document.return_value
    valuation_ref = env["valuations"].document.return_value

    decision_ref.set.assert_not_called()
    decision_ref.update.assert_not_called()
    decision_ref.delete.assert_not_called()

    valuation_ref.set.assert_not_called()
    valuation_ref.update.assert_not_called()
    valuation_ref.delete.assert_not_called()

    env["db"].batch.assert_not_called()
    env["db"].transaction.assert_not_called()
