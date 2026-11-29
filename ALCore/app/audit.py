"""
Read-only blockchain audit verification for Agentic Lender.

Reconstructs mortgage evidence from Firestore and compares it with
the audit hash and loan terms committed to the LoanNote contract.

This module does not mint tokens, submit transactions, or modify
Firestore records.
"""

import logging

from datetime import datetime, timezone

from web3 import Web3

from app.evidence import (
    AuditEvidence,
    AuditEvidenceNotFound,
    AuditEvidenceAmbiguous,
    AuditEvidenceMismatch,
    resolve_audit_evidence,
    validate_document_id,
)

from app.tokenization import (
    AUDIT_EVIDENCE_VERSION,
    build_token_commitment,
    get_existing_tokenization,
)

from app.blockchain import (
    get_web3,
    get_loan_contract,
    prepare_tokenization_data,
)

from app.tokenization import get_existing_tokenization

from app.models import (
    ApplicationStatus,
    AuditVerificationChecks,
    AuditVerificationResponse,
    AuditVerificationStatus,
    LoanApplicationResponse,
    UnderwriterDecision,
)


logger = logging.getLogger(__name__)


def normalize_hash(value) -> str:
    """
    Convert a blockchain or Firestore hash into a consistent format.

    Firestore may contain hexadecimal strings, while Web3 returns
    bytes or HexBytes objects.
    """

    if isinstance(value, str):
        normalized = Web3.to_bytes(hexstr=value)

    elif isinstance(value, (bytes, bytearray)):
        normalized = bytes(value)

    else:
        raise ValueError("Invalid hash format")

    return Web3.to_hex(normalized).lower()


def normalize_audit_hash(value) -> str:
    """Validate that an audit hash contains exactly 32 bytes."""

    normalized = normalize_hash(value)

    if len(Web3.to_bytes(hexstr=normalized)) != 32:
        raise ValueError("Audit hash must contain exactly 32 bytes")

    return normalized


def complete_verification(
    result: AuditVerificationResponse,
    status: AuditVerificationStatus,
    detail: str,
) -> AuditVerificationResponse:
    """Complete a verification attempt with its final outcome."""

    result.status = status
    result.detail = detail
    result.verifiedAt = datetime.now(timezone.utc)

    return result


def prepare_verification_data(
    application: LoanApplicationResponse,
    ai_decision: dict,
    valuation: dict,
) -> dict:
    """
    Reconstruct the values originally committed during tokenization.

    Historical verification must support approved mortgages that have
    subsequently progressed to FUNDED or CLOSED.

    Only a temporary in-memory copy is adjusted for compatibility with
    the existing tokenization preparation functions.
    """

    if application.underwriterDecision != UnderwriterDecision.APPROVED:
        raise ValueError("Application has no valid approval")

    if application.lifecycleStatus not in (
        ApplicationStatus.UNDERWRITER_APPROVED,
        ApplicationStatus.FUNDED,
        ApplicationStatus.CLOSED,
    ):
        raise ValueError("Invalid lifecycle state for an approved mortgage")

    if not application.decidedBy or application.decidedAt is None:
        raise ValueError("Underwriter approval evidence is incomplete")

    application_data = application.model_dump(mode="python")

    # The original preparation functions require the approved state.
    # Later lifecycle transitions do not change the original approval.
    #
    # This adjustment does not modify the Firestore application.
    application_data["lifecycleStatus"] = (
        ApplicationStatus.UNDERWRITER_APPROVED.value
    )

    return prepare_tokenization_data(
        application.applicationId,
        application_data,
        ai_decision,
        valuation,
    )


def resolve_verification_evidence(
    application_id: str,
    record: dict,
) -> AuditEvidence:
    """
    Retrieve the original evidence associated with a tokenized
    mortgage.

    Versioned tokenization records must use their exact evidence
    references. Legacy records may only use evidence that can
    be resolved unambiguously.
    """

    version = record.get("auditEvidenceVersion")

    if version is None:
        # A legacy record must not contain incomplete versioned
        # metadata that could cause unsafe fallback behaviour.
        if any(
            field in record
            for field in (
                "auditEvidenceVersion",
                "aiDecisionId",
                "valuationId",
                "tokenCommitment",
            )
        ):
            raise AuditEvidenceMismatch(
                "Incomplete audit evidence metadata"
            )

        # Do not use potentially newer application references
        # when verifying a historical blockchain commitment.
        return resolve_audit_evidence(application_id)

    if (
        type(version) is not int
        or version != AUDIT_EVIDENCE_VERSION
    ):
        raise AuditEvidenceNotFound(
            "Unsupported audit evidence version"
        )

    decision_id = record.get("aiDecisionId")
    valuation_id = record.get("valuationId")

    # Versioned records must contain valid explicit references.
    # Missing or invalid references must never trigger fallback.
    validate_document_id(decision_id)
    validate_document_id(valuation_id)

    return resolve_audit_evidence(
        application_id,
        decision_id,
        valuation_id,
    )


def verify_application_audit(
    application: LoanApplicationResponse,
) -> AuditVerificationResponse:
    """
    Verify persisted mortgage evidence and its blockchain commitment.

    Versioned tokenization records use exact lending evidence
    references, while legacy records require unambiguous evidence.

    Verification is read-only and must only be performed after
    application-level authorisation has been enforced.
    """

    application_id = application.applicationId

    result = AuditVerificationResponse(
        applicationId=application_id,
        status=AuditVerificationStatus.UNAVAILABLE,
        checks=AuditVerificationChecks(),
        verifiedAt=datetime.now(timezone.utc),
    )

    # ---------------------------------------------------------
    # 1. Retrieve the Firestore tokenization record.
    # ---------------------------------------------------------

    try:
        record = get_existing_tokenization(application_id)

    except Exception:
        logger.exception(
            "Could not retrieve tokenization record for %s",
            application_id,
        )

        return complete_verification(
            result,
            AuditVerificationStatus.UNAVAILABLE,
            "Tokenization record could not be retrieved",
        )

    if record is None:
        return complete_verification(
            result,
            AuditVerificationStatus.NOT_TOKENIZED,
            "No tokenization record exists for this application",
        )

    # Validate ownership before interpreting the record status.
    if record.get("applicationId") != application_id:
        return complete_verification(
            result,
            AuditVerificationStatus.MISMATCH,
            "Tokenization record ownership does not match",
        )

    if record.get("status") == "PENDING":
        return complete_verification(
            result,
            AuditVerificationStatus.PENDING,
            "Mortgage tokenization has not been confirmed",
        )

    if record.get("status") != "COMPLETED":
        return complete_verification(
            result,
            AuditVerificationStatus.UNAVAILABLE,
            "Tokenization record requires manual review",
        )

    # ---------------------------------------------------------
    # 2. Validate persisted blockchain metadata.
    # ---------------------------------------------------------

    token_id = record.get("tokenId")
    chain_id = record.get("chainId")
    contract_address = record.get("contractAddress")
    transaction_hash = record.get("transactionHash")

    if (
        type(token_id) is not int
        or token_id <= 0
        or type(chain_id) is not int
        or chain_id <= 0
        or not isinstance(contract_address, str)
        or not Web3.is_address(contract_address)
        or not isinstance(transaction_hash, str)
    ):
        return complete_verification(
            result,
            AuditVerificationStatus.MISMATCH,
            "Tokenization record contains inconsistent blockchain metadata",
        )

    result.tokenId = token_id
    result.chainId = chain_id
    result.contractAddress = contract_address

    try:
        result.transactionHash = normalize_audit_hash(
            transaction_hash
        )

        result.storedAuditHash = normalize_audit_hash(
            record.get("auditHash")
        )

    except (ValueError, TypeError):
        return complete_verification(
            result,
            AuditVerificationStatus.MISMATCH,
            "Tokenization record contains invalid hash values",
        )

    # ---------------------------------------------------------
    # 3. Resolve the original lending evidence.
    # ---------------------------------------------------------

    try:
        evidence = resolve_verification_evidence(
            application_id,
            record,
        )

    except AuditEvidenceMismatch:
        return complete_verification(
            result,
            AuditVerificationStatus.MISMATCH,
            "Original audit evidence references are inconsistent",
        )

    except (
        AuditEvidenceNotFound,
        AuditEvidenceAmbiguous,
    ):
        return complete_verification(
            result,
            AuditVerificationStatus.UNAVAILABLE,
            "Original mortgage audit evidence could not be uniquely resolved",
        )

    except Exception:
        logger.exception(
            "Could not retrieve audit evidence for %s",
            application_id,
        )

        return complete_verification(
            result,
            AuditVerificationStatus.UNAVAILABLE,
            "Audit evidence could not be retrieved",
        )

    # ---------------------------------------------------------
    # 4. Reconstruct the original mortgage commitment.
    # ---------------------------------------------------------

    try:
        expected = prepare_verification_data(
            application,
            evidence.ai_decision,
            evidence.valuation,
        )

        result.recomputedAuditHash = normalize_audit_hash(
            expected["auditHash"]
        )

    except (
        ValueError,
        TypeError,
        ArithmeticError,
    ):
        return complete_verification(
            result,
            AuditVerificationStatus.MISMATCH,
            "Persisted mortgage approval or evidence is invalid",
        )

    result.checks.recomputedHashMatchesStored = (
        result.recomputedAuditHash
        == result.storedAuditHash
    )

    # Versioned records preserve the exact original values
    # reserved before blockchain transaction submission.
    #
    # Validate this additional commitment without changing the
    # existing SHA-256 hashing algorithm.
    if record.get("auditEvidenceVersion") == (
        AUDIT_EVIDENCE_VERSION
    ):
        expected_commitment = build_token_commitment(
            expected
        )

        if (
            record.get("tokenCommitment")
            != expected_commitment
        ):
            return complete_verification(
                result,
                AuditVerificationStatus.MISMATCH,
                "Mortgage evidence does not match the original reserved commitment",
            )

    # ---------------------------------------------------------
    # 5. Connect to the expected blockchain.
    # ---------------------------------------------------------

    try:
        web3 = get_web3()

        result.checks.chainIdMatches = (
            web3.eth.chain_id == chain_id
        )

        if not result.checks.chainIdMatches:
            return complete_verification(
                result,
                AuditVerificationStatus.MISMATCH,
                "Connected blockchain does not match the tokenization record",
            )

        contract = get_loan_contract(web3)

        result.checks.contractAddressMatches = (
            contract.address.lower()
            == contract_address.lower()
        )

        if not result.checks.contractAddressMatches:
            return complete_verification(
                result,
                AuditVerificationStatus.MISMATCH,
                "Configured contract does not match the tokenization record",
            )

        # Pin blockchain reads to a consistent block.
        verification_block = web3.eth.block_number

        result.verificationBlockNumber = verification_block

        # -----------------------------------------------------
        # 6. Verify the application registry.
        # -----------------------------------------------------

        application_hash = expected["applicationHash"]

        is_tokenized = (
            contract.functions
            .tokenizedApplications(application_hash)
            .call(block_identifier=verification_block)
        )

        if not is_tokenized:
            result.checks.applicationTokenMatches = False

            return complete_verification(
                result,
                AuditVerificationStatus.MISMATCH,
                "Application is not tokenized on the connected contract",
            )

        # -----------------------------------------------------
        # 7. Retrieve the original tokenization event.
        # -----------------------------------------------------

        events = (
            contract.events.LoanTokenized()
            .get_logs(
                from_block=0,
                to_block=verification_block,
                argument_filters={
                    "applicationHash": application_hash,
                },
            )
        )

        result.checks.applicationTokenMatches = (
            len(events) == 1
            and events[0]["args"]["tokenId"] == token_id
            and normalize_hash(
                events[0]["transactionHash"]
            ) == result.transactionHash
            and normalize_hash(
                events[0]["args"]["applicationHash"]
            ) == normalize_hash(application_hash)
        )

        if not result.checks.applicationTokenMatches:
            return complete_verification(
                result,
                AuditVerificationStatus.MISMATCH,
                "Application token or transaction reference does not match",
            )

        tokenization_event = events[0]

        result.eventAuditHash = normalize_audit_hash(
            tokenization_event["args"]["auditHash"]
        )

        # -----------------------------------------------------
        # 8. Verify the original transaction receipt.
        # -----------------------------------------------------

        receipt = web3.eth.get_transaction_receipt(
            result.transactionHash
        )

        result.transactionBlockNumber = receipt["blockNumber"]

        receipt_contract = receipt.get("to")

        result.checks.transactionReceiptMatches = (
            receipt["status"] == 1
            and receipt_contract is not None
            and receipt_contract.lower()
            == contract.address.lower()
            and normalize_hash(
                receipt["transactionHash"]
            ) == result.transactionHash
            and receipt["blockNumber"]
            == tokenization_event["blockNumber"]
            and normalize_hash(receipt["blockHash"])
            == normalize_hash(tokenization_event["blockHash"])
            and receipt["blockNumber"] <= verification_block
        )

        # -----------------------------------------------------
        # 9. Retrieve the original on-chain loan information.
        # -----------------------------------------------------

        loan = (
            contract.functions
            .loans(token_id)
            .call(block_identifier=verification_block)
        )

        (
            on_chain_principal,
            on_chain_apr,
            on_chain_term,
            on_chain_borrower,
            on_chain_audit_hash,
            _issued_at,
        ) = loan

        result.onChainAuditHash = normalize_audit_hash(
            on_chain_audit_hash
        )

        # -----------------------------------------------------
        # 10. Compare audit commitments.
        # -----------------------------------------------------

        result.checks.recomputedHashMatchesOnChain = (
            result.recomputedAuditHash
            == result.onChainAuditHash
        )

        result.checks.storedHashMatchesOnChain = (
            result.storedAuditHash
            == result.onChainAuditHash
        )

        result.checks.eventAuditHashMatches = (
            result.eventAuditHash
            == result.onChainAuditHash
        )

        # -----------------------------------------------------
        # 11. Verify individual mortgage terms.
        # -----------------------------------------------------

        result.checks.principalMatches = (
            on_chain_principal
            == expected["principalCents"]
        )

        result.checks.aprMatches = (
            on_chain_apr
            == expected["aprBasisPoints"]
        )

        result.checks.termMatches = (
            on_chain_term
            == expected["termMonths"]
        )

        result.checks.borrowerIdentifierMatches = (
            normalize_hash(on_chain_borrower)
            == normalize_hash(
                expected["borrowerPublicId"]
            )
        )

    except Exception:
        logger.exception(
            "Blockchain verification failed for %s",
            application_id,
        )

        # Preserve any previously established mismatch.
        if any(
            check is False
            for check in result.checks.model_dump().values()
        ):
            return complete_verification(
                result,
                AuditVerificationStatus.MISMATCH,
                "An integrity mismatch was detected; some checks could not be completed",
            )

        return complete_verification(
            result,
            AuditVerificationStatus.UNAVAILABLE,
            "Blockchain verification could not be completed",
        )

    # ---------------------------------------------------------
    # 12. Determine the final outcome.
    # ---------------------------------------------------------

    checks = result.checks.model_dump()

    if any(
        check is False
        for check in checks.values()
    ):
        return complete_verification(
            result,
            AuditVerificationStatus.MISMATCH,
            "One or more audit integrity checks failed",
        )

    if not all(
        check is True
        for check in checks.values()
    ):
        return complete_verification(
            result,
            AuditVerificationStatus.UNAVAILABLE,
            "Not all audit integrity checks could be completed",
        )

    return complete_verification(
        result,
        AuditVerificationStatus.VERIFIED,
        "All audit integrity checks passed",
    )
