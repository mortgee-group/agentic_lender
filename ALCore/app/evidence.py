"""
Retrieve persisted mortgage lending evidence for blockchain auditing.

Supports exact Firestore document references and legacy applications
that do not yet contain explicit evidence identifiers.

This module performs read-only Firestore operations.
"""

from dataclasses import dataclass

from google.cloud.firestore_v1 import FieldFilter

from app.firebase import db


class AuditEvidenceError(ValueError):
    """Base exception for invalid or unavailable audit evidence."""


class AuditEvidenceNotFound(AuditEvidenceError):
    """Required lending evidence could not be located."""


class AuditEvidenceMismatch(AuditEvidenceError):
    """Evidence is inconsistent with the requested application."""


class AuditEvidenceAmbiguous(AuditEvidenceError):
    """Multiple evidence records exist without an explicit reference."""


@dataclass(frozen=True)
class AuditEvidence:
    """
    Exact evidence selected for mortgage tokenization or verification.

    Document identifiers allow the original lending evidence to be
    retrieved without relying on an unordered Firestore query.
    """

    ai_decision_id: str
    valuation_id: str
    ai_decision: dict
    valuation: dict


def validate_document_id(document_id: str) -> None:
    """Reject invalid Firestore document identifiers."""

    if (
        not isinstance(document_id, str)
        or not document_id.strip()
        or "/" in document_id
        or document_id in (".", "..")
    ):
        raise AuditEvidenceMismatch(
            "Invalid audit evidence document identifier"
        )


def get_evidence_document(
    collection_name: str,
    document_id: str,
    application_id: str,
) -> dict:
    """
    Retrieve an exact evidence document and validate its ownership.

    A document belonging to another application must never be
    accepted as part of the requested mortgage's audit evidence.
    """

    validate_document_id(document_id)

    snapshot = (
        db.collection(collection_name)
        .document(document_id)
        .get()
    )

    if not snapshot.exists:
        raise AuditEvidenceNotFound(
            f"Referenced {collection_name} evidence was not found"
        )

    record = snapshot.to_dict()

    if not isinstance(record, dict):
        raise AuditEvidenceMismatch(
            f"Invalid {collection_name} evidence record"
        )

    if record.get("applicationId") != application_id:
        raise AuditEvidenceMismatch(
            f"Referenced {collection_name} evidence belongs "
            "to another application"
        )

    return record


def find_unique_evidence_document(
    collection_name: str,
    application_id: str,
) -> tuple[str, dict]:
    """
    Resolve evidence for an application without an explicit reference.

    Retrieve at most two matching documents. If multiple records
    exist, the original evidence cannot safely be selected without
    additional information.
    """

    documents = list(
        db.collection(collection_name)
        .where(
            filter=FieldFilter(
                "applicationId",
                "==",
                application_id,
            )
        )
        .limit(2)
        .stream()
    )

    if not documents:
        raise AuditEvidenceNotFound(
            f"No {collection_name} evidence exists "
            "for this application"
        )

    if len(documents) > 1:
        raise AuditEvidenceAmbiguous(
            f"Multiple {collection_name} evidence records exist "
            "without an explicit document reference"
        )

    document = documents[0]
    record = document.to_dict()

    validate_document_id(document.id)

    if (
        not isinstance(record, dict)
        or record.get("applicationId") != application_id
    ):
        raise AuditEvidenceMismatch(
            f"Invalid {collection_name} evidence ownership"
        )

    return document.id, record


def resolve_evidence_document(
    collection_name: str,
    application_id: str,
    document_id: str | None = None,
) -> tuple[str, dict]:
    """
    Resolve an explicit evidence reference when available.

    Legacy applications may use unique-document resolution, but
    ambiguous evidence must never be selected arbitrarily.
    """

    if document_id is not None:
        record = get_evidence_document(
            collection_name,
            document_id,
            application_id,
        )

        return document_id, record

    return find_unique_evidence_document(
        collection_name,
        application_id,
    )


def resolve_audit_evidence(
    application_id: str,
    ai_decision_id: str | None = None,
    valuation_id: str | None = None,
) -> AuditEvidence:
    """
    Retrieve the AI decision and valuation for a mortgage application.

    Explicit document references take precedence over legacy lookup.
    The original evidence structure is preserved so the existing
    SHA-256 hashing algorithm remains compatible.
    """

    resolved_decision_id, decision_record = (
        resolve_evidence_document(
            "aiDecisions",
            application_id,
            ai_decision_id,
        )
    )

    resolved_valuation_id, valuation_record = (
        resolve_evidence_document(
            "valuations",
            application_id,
            valuation_id,
        )
    )

    # The original AL-AI response was used during tokenization.
    # Do not substitute the surrounding Firestore decision document.
    ai_decision = decision_record.get("aiResponse")

    if (
        not isinstance(ai_decision, dict)
        or not ai_decision.get("credit_memo")
    ):
        raise AuditEvidenceNotFound(
            "AI credit memorandum is missing"
        )

    # The existing hashing algorithm uses the complete valuation
    # document, including its original Firestore timestamp.
    if not valuation_record.get("valuationPrediction"):
        raise AuditEvidenceNotFound(
            "Property valuation is missing"
        )

    return AuditEvidence(
        ai_decision_id=resolved_decision_id,
        valuation_id=resolved_valuation_id,
        ai_decision=ai_decision,
        valuation=valuation_record,
    )
