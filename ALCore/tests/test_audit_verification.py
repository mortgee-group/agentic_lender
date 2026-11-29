"""
Tests for read-only mortgage audit verification.

The tests preserve the real audit hashing and mortgage preparation
logic while mocking external Firestore and blockchain operations.

Covers evidence integrity, blockchain transaction verification,
mortgage terms, application authorisation and service failures.
"""

from copy import deepcopy
from datetime import datetime, timezone
from unittest.mock import MagicMock, patch

import pytest

from fastapi.testclient import TestClient
from web3 import Web3

from app.main import app
from app.auth import verify_firebase_token

from app.audit import (
    normalize_audit_hash,
    prepare_verification_data,
    resolve_verification_evidence,
    verify_application_audit,
)

from app.evidence import (
    AuditEvidence,
    AuditEvidenceNotFound,
    AuditEvidenceAmbiguous,
    AuditEvidenceMismatch,
)

from app.tokenization import build_token_commitment

from app.blockchain import prepare_tokenization_data

from app.models import (
    ApplicationStatus,
    AuditVerificationResponse,
    AuditVerificationStatus,
    LoanApplicationResponse,
    UnderwriterDecision,
    UserProfile,
    UserRole,
)


client = TestClient(app)

APPLICATION_ID = "audit-test-application"
BORROWER_ID = "borrower-001"
BROKER_ID = "broker-001"
UNDERWRITER_ID = "underwriter-001"

TOKEN_ID = 1
CHAIN_ID = 31337
MINT_BLOCK = 2
VERIFICATION_BLOCK = 5

CONTRACT_ADDRESS = "0x" + "11" * 20
OTHER_CONTRACT_ADDRESS = "0x" + "22" * 20

TRANSACTION_HASH = "0x" + "ab" * 32
BLOCK_HASH = "0x" + "cd" * 32
DIFFERENT_HASH = "0x" + "ef" * 32

AUDIT_ENDPOINT = (
    f"/applications/{APPLICATION_ID}/audit/verify"
)

FIXED_TIMESTAMP = datetime(
    2026, 11, 28, 12, 0, 0,
    tzinfo=timezone.utc,
)


# ---------------------------------------------------------
# Test fixtures
# ---------------------------------------------------------


@pytest.fixture
def approved_application():
    """Create a complete approved mortgage application."""

    return LoanApplicationResponse(
        applicationId=APPLICATION_ID,
        borrowerId=BORROWER_ID,
        brokerId=BROKER_ID,

        householdAnnualGrossIncome=100000,
        existingDebtLiabilities=10000,
        deposit=50000,
        requestedMortgageTerm=30,
        sellerAskingPrice=300000,

        property={
            "county": "Kilkenny",
            "floor_area": 120,
            "bedrooms": 3,
            "bathrooms": 2,
            "year_built": 2015,
            "property_type": "DETACHED",
            "ber_rating": "B2",
        },

        requestedLoanAmount=250000,
        approvedLoanAmount=250000,
        approvedAprBasisPoints=400,
        interestRateConfirmed=True,

        lifecycleStatus=ApplicationStatus.UNDERWRITER_APPROVED,
        underwriterDecision=UnderwriterDecision.APPROVED,

        decidedBy=UNDERWRITER_ID,
        decidedAt=FIXED_TIMESTAMP,

        createdAt=FIXED_TIMESTAMP,
        updatedAt=FIXED_TIMESTAMP,
        submittedAt=FIXED_TIMESTAMP,
    )


@pytest.fixture
def ai_decision():
    """Representative persisted AL-AI lending evidence."""

    return {
        "decision": "APPROVE",
        "credit_memo": {
            "recommendation": "Approve mortgage",
            "riskAssessment": "Acceptable lending risk",
        },
    }


@pytest.fixture
def valuation():
    """Representative persisted property valuation evidence."""

    return {
        "applicationId": APPLICATION_ID,
        "valuationPrediction": 310000,
        "valuationData": {
            "county": "Kilkenny",
            "floor_area": 120,
            "bedrooms": 3,
            "bathrooms": 2,
            "year_built": 2015,
            "property_type": "DETACHED",
            "ber_rating": "B2",
        },
        "createdAt": FIXED_TIMESTAMP,
    }


@pytest.fixture
def expected_token_data(
    approved_application,
    ai_decision,
    valuation,
):
    """
    Generate the original tokenization values using real production
    hashing and mortgage conversion logic.

    This represents the evidence originally committed at minting time.
    """

    return prepare_tokenization_data(
        APPLICATION_ID,
        approved_application.model_dump(mode="python"),
        ai_decision,
        valuation,
    )


@pytest.fixture
def tokenization_record(expected_token_data):
    """Create the completed Firestore tokenization record."""

    return {
        "applicationId": APPLICATION_ID,
        "status": "COMPLETED",
        "tokenId": TOKEN_ID,
        "chainId": CHAIN_ID,
        "contractAddress": CONTRACT_ADDRESS,
        "transactionHash": TRANSACTION_HASH,
        "auditHash": Web3.to_hex(
            expected_token_data["auditHash"]
        ),
        "createdAt": FIXED_TIMESTAMP,
        "completedAt": FIXED_TIMESTAMP,
    }


@pytest.fixture
def blockchain_state(expected_token_data):
    """
    Represent the original mortgage committed to the blockchain.

    The stored values are constructed before tampering tests modify
    the corresponding Firestore evidence.
    """

    loan = [
        expected_token_data["principalCents"],
        expected_token_data["aprBasisPoints"],
        expected_token_data["termMonths"],
        expected_token_data["borrowerPublicId"],
        expected_token_data["auditHash"],
        int(FIXED_TIMESTAMP.timestamp()),
    ]

    event = {
        "args": {
            "tokenId": TOKEN_ID,
            "applicationHash": (
                expected_token_data["applicationHash"]
            ),
            "auditHash": expected_token_data["auditHash"],
        },
        "transactionHash": Web3.to_bytes(
            hexstr=TRANSACTION_HASH
        ),
        "blockNumber": MINT_BLOCK,
        "blockHash": Web3.to_bytes(
            hexstr=BLOCK_HASH
        ),
    }

    receipt = {
        "status": 1,
        "to": CONTRACT_ADDRESS,
        "transactionHash": Web3.to_bytes(
            hexstr=TRANSACTION_HASH
        ),
        "blockNumber": MINT_BLOCK,
        "blockHash": Web3.to_bytes(
            hexstr=BLOCK_HASH
        ),
    }

    return {
        "loan": loan,
        "event": event,
        "receipt": receipt,
    }


@pytest.fixture
def audit_environment(
    ai_decision,
    valuation,
    tokenization_record,
    blockchain_state,
):
    """
    Mock Firestore evidence retrieval and blockchain operations.

    Preserve real audit hashing, reference selection, mortgage
    term preparation and blockchain integrity comparisons.
    """

    evidence = AuditEvidence(
        ai_decision_id="decision-123",
        valuation_id="valuation-123",
        ai_decision=ai_decision,
        valuation=valuation,
    )

    web3 = MagicMock()

    web3.eth.chain_id = CHAIN_ID
    web3.eth.block_number = VERIFICATION_BLOCK

    contract = MagicMock()
    contract.address = CONTRACT_ADDRESS

    contract.functions.tokenizedApplications.return_value.call.return_value = (
        True
    )

    contract.functions.loans.return_value.call.return_value = (
        blockchain_state["loan"]
    )

    event_query = contract.events.LoanTokenized.return_value

    event_query.get_logs.return_value = [
        blockchain_state["event"]
    ]

    web3.eth.get_transaction_receipt.return_value = (
        blockchain_state["receipt"]
    )

    with (
        patch(
            "app.audit.get_existing_tokenization",
            return_value=tokenization_record,
        ) as mock_record,

        patch(
            "app.audit.resolve_audit_evidence",
            return_value=evidence,
        ) as mock_evidence,

        patch(
            "app.audit.get_web3",
            return_value=web3,
        ) as mock_web3,

        patch(
            "app.audit.get_loan_contract",
            return_value=contract,
        ) as mock_contract,
    ):
        yield {
            "web3": web3,
            "contract": contract,
            "event_query": event_query,
            "mock_record": mock_record,
            "mock_evidence": mock_evidence,
            "mock_web3": mock_web3,
            "mock_contract": mock_contract,
            "blockchain_state": blockchain_state,
            "tokenization_record": tokenization_record,
            "evidence": evidence,
        }


# ---------------------------------------------------------
# Successful audit verification
# ---------------------------------------------------------


def test_valid_mortgage_audit_is_verified(
    approved_application,
    audit_environment,
):
    """A valid mortgage must pass every integrity check."""

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.VERIFIED

    assert result.applicationId == APPLICATION_ID
    assert result.tokenId == TOKEN_ID
    assert result.chainId == CHAIN_ID

    assert result.transactionHash == TRANSACTION_HASH
    assert result.contractAddress == CONTRACT_ADDRESS

    assert result.transactionBlockNumber == MINT_BLOCK

    assert (
        result.verificationBlockNumber
        == VERIFICATION_BLOCK
    )

    assert (
        result.recomputedAuditHash
        == result.storedAuditHash
        == result.onChainAuditHash
        == result.eventAuditHash
    )

    checks = result.checks.model_dump()

    assert len(checks) == 12
    assert all(value is True for value in checks.values())

    assert result.verifiedAt.tzinfo is not None


def test_verification_retrieves_expected_application_evidence(
    approved_application,
    audit_environment,
):
    """Retrieve evidence associated with the requested application."""

    verify_application_audit(approved_application)

    audit_environment["mock_record"].assert_called_once_with(
        APPLICATION_ID
    )

    audit_environment["mock_evidence"].assert_called_once_with(
        APPLICATION_ID
    )


def test_verification_queries_consistent_blockchain_state(
    approved_application,
    expected_token_data,
    audit_environment,
):
    """Blockchain state reads must use the selected verification block."""

    verify_application_audit(approved_application)

    contract = audit_environment["contract"]

    contract.functions.tokenizedApplications.assert_called_once_with(
        expected_token_data["applicationHash"]
    )

    contract.functions.tokenizedApplications.return_value.call.assert_called_once_with(
        block_identifier=VERIFICATION_BLOCK
    )

    contract.functions.loans.assert_called_once_with(
        TOKEN_ID
    )

    contract.functions.loans.return_value.call.assert_called_once_with(
        block_identifier=VERIFICATION_BLOCK
    )

    audit_environment["event_query"].get_logs.assert_called_once_with(
        from_block=0,
        to_block=VERIFICATION_BLOCK,
        argument_filters={
            "applicationHash": (
                expected_token_data["applicationHash"]
            ),
        },
    )


# ---------------------------------------------------------
# Audit evidence tampering
# ---------------------------------------------------------


def test_modified_credit_memorandum_is_detected(
    approved_application,
    ai_decision,
    audit_environment,
):
    """Changing the credit memo must invalidate the original hash."""

    ai_decision["credit_memo"]["recommendation"] = (
        "Modified lending recommendation"
    )

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.MISMATCH

    assert result.checks.recomputedHashMatchesStored is False
    assert result.checks.recomputedHashMatchesOnChain is False

    # The original Firestore and blockchain hashes remain equal.
    assert result.checks.storedHashMatchesOnChain is True


def test_modified_property_valuation_is_detected(
    approved_application,
    valuation,
    audit_environment,
):
    """Changing the valuation must invalidate the evidence hash."""

    valuation["valuationPrediction"] = 400000

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.MISMATCH
    assert result.checks.recomputedHashMatchesStored is False
    assert result.checks.recomputedHashMatchesOnChain is False


def test_modified_underwriter_identity_is_detected(
    approved_application,
    audit_environment,
):
    """The original human approval identity is part of the hash."""

    approved_application.decidedBy = "different-underwriter"

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.MISMATCH
    assert result.checks.recomputedHashMatchesStored is False


def test_modified_approval_timestamp_is_detected(
    approved_application,
    audit_environment,
):
    """Changing the approval timestamp must invalidate the evidence."""

    approved_application.decidedAt = datetime(
        2026, 11, 29, 12, 0, 0,
        tzinfo=timezone.utc,
    )

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.MISMATCH
    assert result.checks.recomputedHashMatchesOnChain is False


def test_modified_approved_principal_is_detected(
    approved_application,
    audit_environment,
):
    """Principal changes must fail both hash and loan term checks."""

    approved_application.approvedLoanAmount = 260000

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.MISMATCH
    assert result.checks.recomputedHashMatchesStored is False
    assert result.checks.principalMatches is False


def test_modified_approved_apr_is_detected(
    approved_application,
    audit_environment,
):
    """APR changes must fail both hash and loan term checks."""

    approved_application.approvedAprBasisPoints = 450

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.MISMATCH
    assert result.checks.recomputedHashMatchesStored is False
    assert result.checks.aprMatches is False


def test_modified_mortgage_term_is_detected(
    approved_application,
    audit_environment,
):
    """
    The original hash does not directly include mortgage duration.

    Independent on-chain loan term verification must detect changes.
    """

    approved_application.requestedMortgageTerm = 25

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.MISMATCH
    assert result.checks.termMatches is False

    # This demonstrates why checking only the audit hash is insufficient.
    assert result.checks.recomputedHashMatchesStored is True


def test_modified_borrower_identifier_is_detected(
    approved_application,
    audit_environment,
):
    """The on-chain borrower identifier must match the application."""

    approved_application.borrowerId = "different-borrower"

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.MISMATCH

    assert (
        result.checks.borrowerIdentifierMatches
        is False
    )


# ---------------------------------------------------------
# Audit hash verification
# ---------------------------------------------------------


def test_modified_firestore_audit_hash_is_detected(
    approved_application,
    tokenization_record,
    audit_environment,
):
    tokenization_record["auditHash"] = DIFFERENT_HASH

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.MISMATCH

    assert result.checks.recomputedHashMatchesStored is False
    assert result.checks.storedHashMatchesOnChain is False

    assert result.checks.recomputedHashMatchesOnChain is True


def test_modified_on_chain_audit_hash_is_detected(
    approved_application,
    blockchain_state,
    audit_environment,
):
    blockchain_state["loan"][4] = Web3.to_bytes(
        hexstr=DIFFERENT_HASH
    )

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.MISMATCH

    assert result.checks.recomputedHashMatchesOnChain is False
    assert result.checks.storedHashMatchesOnChain is False
    assert result.checks.eventAuditHashMatches is False


def test_modified_event_audit_hash_is_detected(
    approved_application,
    blockchain_state,
    audit_environment,
):
    blockchain_state["event"]["args"]["auditHash"] = (
        Web3.to_bytes(hexstr=DIFFERENT_HASH)
    )

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.MISMATCH

    assert result.checks.eventAuditHashMatches is False

    # Other hash commitments remain valid.
    assert result.checks.recomputedHashMatchesStored is True
    assert result.checks.recomputedHashMatchesOnChain is True


def test_hash_normalization_supports_bytes_and_hex_strings():
    """Equivalent binary and hexadecimal values must compare equally."""

    hash_bytes = Web3.to_bytes(
        hexstr=TRANSACTION_HASH
    )

    assert normalize_audit_hash(hash_bytes) == TRANSACTION_HASH

    assert (
        normalize_audit_hash(TRANSACTION_HASH)
        == TRANSACTION_HASH
    )

    assert (
        normalize_audit_hash(TRANSACTION_HASH[2:])
        == TRANSACTION_HASH
    )


@pytest.mark.parametrize(
    "invalid_hash",
    [
        None,
        "",
        "invalid-hash",
        "0x1234",
        b"\x01\x02",
    ],
)
def test_invalid_audit_hashes_are_rejected(invalid_hash):
    """Audit hashes must contain exactly 32 bytes."""

    with pytest.raises((ValueError, TypeError)):
        normalize_audit_hash(invalid_hash)


# ---------------------------------------------------------
# Blockchain mortgage term checks
# ---------------------------------------------------------


@pytest.mark.parametrize(
    "loan_index,modified_value,check_name",
    [
        (0, 26000000, "principalMatches"),
        (1, 500, "aprMatches"),
        (2, 300, "termMatches"),
        (
            3,
            Web3.keccak(text="different-borrower"),
            "borrowerIdentifierMatches",
        ),
    ],
)
def test_inconsistent_on_chain_loan_terms_are_detected(
    loan_index,
    modified_value,
    check_name,
    approved_application,
    blockchain_state,
    audit_environment,
):
    """Each on-chain mortgage field must be verified independently."""

    blockchain_state["loan"][loan_index] = modified_value

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.MISMATCH

    assert getattr(result.checks, check_name) is False


# ---------------------------------------------------------
# Blockchain network and contract identity
# ---------------------------------------------------------


def test_incorrect_chain_id_is_detected(
    approved_application,
    audit_environment,
):
    audit_environment["web3"].eth.chain_id = 1

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.MISMATCH

    assert result.checks.chainIdMatches is False

    # Do not attempt contract queries on the wrong network.
    audit_environment["mock_contract"].assert_not_called()


def test_incorrect_contract_address_is_detected(
    approved_application,
    audit_environment,
):
    audit_environment["contract"].address = (
        OTHER_CONTRACT_ADDRESS
    )

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.MISMATCH

    assert result.checks.contractAddressMatches is False

    audit_environment[
        "contract"
    ].functions.loans.assert_not_called()


# ---------------------------------------------------------
# Application and token mapping
# ---------------------------------------------------------


def test_application_not_tokenized_on_chain_is_detected(
    approved_application,
    audit_environment,
):
    contract = audit_environment["contract"]

    contract.functions.tokenizedApplications.return_value.call.return_value = (
        False
    )

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.MISMATCH

    assert result.checks.applicationTokenMatches is False

    contract.functions.loans.assert_not_called()


def test_missing_tokenization_event_is_detected(
    approved_application,
    audit_environment,
):
    audit_environment["event_query"].get_logs.return_value = []

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.MISMATCH

    assert result.checks.applicationTokenMatches is False


def test_duplicate_tokenization_events_are_detected(
    approved_application,
    blockchain_state,
    audit_environment,
):
    event = blockchain_state["event"]

    audit_environment["event_query"].get_logs.return_value = [
        event,
        deepcopy(event),
    ]

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.MISMATCH

    assert result.checks.applicationTokenMatches is False


def test_incorrect_token_id_is_detected(
    approved_application,
    tokenization_record,
    audit_environment,
):
    tokenization_record["tokenId"] = 999

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.MISMATCH

    assert result.checks.applicationTokenMatches is False


def test_incorrect_transaction_reference_is_detected(
    approved_application,
    tokenization_record,
    audit_environment,
):
    tokenization_record["transactionHash"] = DIFFERENT_HASH

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.MISMATCH

    assert result.checks.applicationTokenMatches is False


def test_incorrect_application_hash_in_event_is_detected(
    approved_application,
    blockchain_state,
    audit_environment,
):
    blockchain_state["event"]["args"]["applicationHash"] = (
        Web3.keccak(text="different-application")
    )

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.MISMATCH

    assert result.checks.applicationTokenMatches is False


# ---------------------------------------------------------
# Original transaction receipt verification
# ---------------------------------------------------------


@pytest.mark.parametrize(
    "field,modified_value",
    [
        ("status", 0),
        ("to", OTHER_CONTRACT_ADDRESS),
        ("to", None),
        (
            "transactionHash",
            Web3.to_bytes(hexstr=DIFFERENT_HASH),
        ),
        ("blockNumber", MINT_BLOCK + 1),
        (
            "blockHash",
            Web3.to_bytes(hexstr=DIFFERENT_HASH),
        ),
    ],
)
def test_inconsistent_transaction_receipt_is_detected(
    field,
    modified_value,
    approved_application,
    blockchain_state,
    audit_environment,
):
    """The original mint transaction must match its stored reference."""

    blockchain_state["receipt"][field] = modified_value

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.MISMATCH

    assert result.checks.transactionReceiptMatches is False


def test_receipt_after_verification_block_is_rejected(
    approved_application,
    blockchain_state,
    audit_environment,
):
    future_block = VERIFICATION_BLOCK + 1

    blockchain_state["receipt"]["blockNumber"] = future_block
    blockchain_state["event"]["blockNumber"] = future_block

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.MISMATCH

    assert result.checks.transactionReceiptMatches is False


# ---------------------------------------------------------
# Missing or invalid tokenization records
# ---------------------------------------------------------


def test_missing_tokenization_record(
    approved_application,
    audit_environment,
):
    audit_environment["mock_record"].return_value = None

    result = verify_application_audit(
        approved_application
    )

    assert (
        result.status
        == AuditVerificationStatus.NOT_TOKENIZED
    )

    audit_environment["mock_web3"].assert_not_called()

    audit_environment["mock_evidence"].assert_not_called()


def test_pending_tokenization_record(
    approved_application,
    audit_environment,
):
    audit_environment["mock_record"].return_value = {
        "applicationId": APPLICATION_ID,
        "status": "PENDING",
    }

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.PENDING

    audit_environment["mock_web3"].assert_not_called()


def test_unknown_tokenization_status(
    approved_application,
    tokenization_record,
    audit_environment,
):
    tokenization_record["status"] = "UNKNOWN"

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.UNAVAILABLE

    audit_environment["mock_web3"].assert_not_called()


@pytest.mark.parametrize(
    "field,modified_value",
    [
        ("applicationId", "different-application"),
        ("tokenId", 0),
        ("tokenId", -1),
        ("tokenId", True),
        ("tokenId", None),
        ("chainId", 0),
        ("chainId", True),
        ("contractAddress", "invalid-address"),
        ("contractAddress", None),
        ("transactionHash", "invalid-hash"),
        ("auditHash", "0x1234"),
    ],
)
def test_invalid_tokenization_metadata_is_detected(
    field,
    modified_value,
    approved_application,
    tokenization_record,
    audit_environment,
):
    tokenization_record[field] = modified_value

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.MISMATCH

    audit_environment["mock_web3"].assert_not_called()


# ---------------------------------------------------------
# Missing evidence and infrastructure failures
# ---------------------------------------------------------


@pytest.mark.parametrize(
    "evidence_error",
    [
        AuditEvidenceNotFound("AI decision is missing"),
        AuditEvidenceNotFound("AI response is missing"),
        AuditEvidenceNotFound("Credit memorandum is missing"),
        AuditEvidenceNotFound("Valuation is missing"),
        AuditEvidenceNotFound("Valuation prediction is missing"),
    ],
)
def test_missing_audit_evidence_is_unavailable(
    evidence_error,
    approved_application,
    audit_environment,
):
    """
    Missing required evidence must prevent successful
    blockchain audit verification.
    """

    audit_environment["mock_evidence"].side_effect = (
        evidence_error
    )

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.UNAVAILABLE

    audit_environment["mock_web3"].assert_not_called()


@pytest.mark.parametrize(
    "dependency",
    [
        "mock_record",
        "mock_evidence",
    ],
)
def test_firestore_failure_is_handled(
    dependency,
    approved_application,
    audit_environment,
):
    audit_environment[dependency].side_effect = (
        ConnectionError(
            "Internal Firestore connection error"
        )
    )

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.UNAVAILABLE

    assert (
        "Internal Firestore connection error"
        not in result.detail
    )


def test_blockchain_unavailable(
    approved_application,
    audit_environment,
):
    audit_environment["mock_web3"].side_effect = (
        ConnectionError("Internal blockchain RPC error")
    )

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.UNAVAILABLE

    assert result.checks.chainIdMatches is None

    assert "Internal blockchain RPC error" not in result.detail


def test_missing_contract_is_handled(
    approved_application,
    audit_environment,
):
    audit_environment["mock_contract"].side_effect = (
        ValueError("No contract deployed")
    )

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.UNAVAILABLE

    assert result.checks.chainIdMatches is True
    assert result.checks.contractAddressMatches is None


def test_transaction_receipt_unavailable(
    approved_application,
    audit_environment,
):
    audit_environment[
        "web3"
    ].eth.get_transaction_receipt.side_effect = (
        ConnectionError("Receipt unavailable")
    )

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.UNAVAILABLE

    assert result.checks.transactionReceiptMatches is None


def test_known_mismatch_is_preserved_when_blockchain_fails(
    approved_application,
    ai_decision,
    audit_environment,
):
    """
    A detected evidence mismatch must not be hidden by a later
    infrastructure failure.
    """

    ai_decision["credit_memo"]["recommendation"] = (
        "Modified evidence"
    )

    audit_environment["mock_web3"].side_effect = (
        ConnectionError("Blockchain unavailable")
    )

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.MISMATCH

    assert result.checks.recomputedHashMatchesStored is False

    assert result.checks.chainIdMatches is None


# ---------------------------------------------------------
# Historical mortgage verification
# ---------------------------------------------------------


@pytest.mark.parametrize(
    "lifecycle_status",
    [
        ApplicationStatus.FUNDED,
        ApplicationStatus.CLOSED,
    ],
)
def test_previously_approved_mortgage_remains_verifiable(
    lifecycle_status,
    approved_application,
    audit_environment,
):
    """
    Historical mortgage verification must not depend on the
    application remaining in its original approved state.
    """

    approved_application.lifecycleStatus = lifecycle_status

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.VERIFIED

    # Verification must not change the actual application lifecycle.
    assert approved_application.lifecycleStatus == lifecycle_status


def test_rejected_mortgage_cannot_pass_verification(
    approved_application,
    audit_environment,
):
    approved_application.lifecycleStatus = ApplicationStatus.CLOSED

    approved_application.underwriterDecision = (
        UnderwriterDecision.REJECTED
    )

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.MISMATCH


@pytest.mark.parametrize(
    "field",
    [
        "decidedBy",
        "decidedAt",
    ],
)
def test_incomplete_human_approval_is_rejected(
    field,
    approved_application,
    audit_environment,
):
    setattr(approved_application, field, None)

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.MISMATCH


def test_prepare_verification_does_not_modify_application(
    approved_application,
    ai_decision,
    valuation,
):
    approved_application.lifecycleStatus = (
        ApplicationStatus.FUNDED
    )

    original = approved_application.model_dump(
        mode="python"
    )

    prepare_verification_data(
        approved_application,
        ai_decision,
        valuation,
    )

    assert approved_application.model_dump(
        mode="python"
    ) == original


# ---------------------------------------------------------
# Read-only operation
# ---------------------------------------------------------


def test_repeated_verification_does_not_submit_transactions(
    approved_application,
    audit_environment,
):
    """
    Repeated audit checks must not mint tokens or submit
    transactions to the blockchain.
    """

    first_result = verify_application_audit(
        approved_application
    )

    second_result = verify_application_audit(
        approved_application
    )

    assert first_result.status == AuditVerificationStatus.VERIFIED

    assert second_result.status == AuditVerificationStatus.VERIFIED

    assert (
        first_result.recomputedAuditHash
        == second_result.recomputedAuditHash
    )

    assert first_result.tokenId == second_result.tokenId

    contract = audit_environment["contract"]
    web3 = audit_environment["web3"]

    contract.functions.tokenizeLoan.assert_not_called()

    web3.eth.send_transaction.assert_not_called()
    web3.eth.send_raw_transaction.assert_not_called()

    web3.eth.wait_for_transaction_receipt.assert_not_called()


# ---------------------------------------------------------
# Audit verification API authorisation
# ---------------------------------------------------------


@pytest.fixture
def authenticate():
    """
    Override Firebase authentication without bypassing the
    real role-based and application ownership checks.
    """

    original_overrides = app.dependency_overrides.copy()

    app.dependency_overrides.clear()

    def authenticate_user(uid, role):
        app.dependency_overrides[verify_firebase_token] = (
            lambda: {"uid": uid}
        )

        profile = UserProfile(
            uid=uid,
            email=f"{uid}@example.com",
            role=role,
            display_name="Audit Test User",
        )

        return patch(
            "app.permissions.get_user_profile",
            return_value=profile,
        )

    yield authenticate_user

    app.dependency_overrides.clear()

    app.dependency_overrides.update(original_overrides)


@pytest.mark.parametrize(
    "uid,role",
    [
        (BORROWER_ID, UserRole.BORROWER),
        (BROKER_ID, UserRole.BROKER),
        (UNDERWRITER_ID, UserRole.UNDERWRITER),
        ("different-underwriter", UserRole.UNDERWRITER),
    ],
)
def test_authorised_users_can_verify_application_audit(
    uid,
    role,
    authenticate,
    approved_application,
    audit_environment,
):
    """
    Borrowers and brokers are restricted to their applications.

    Underwriters retain portfolio-wide application access.
    """

    with (
        authenticate(uid, role),
        patch(
            "app.main.get_application",
            return_value=approved_application,
        ),
    ):
        response = client.get(AUDIT_ENDPOINT)

    assert response.status_code == 200

    result = AuditVerificationResponse.model_validate(
        response.json()
    )

    assert result.status == AuditVerificationStatus.VERIFIED

    assert result.applicationId == APPLICATION_ID

    # The API must not expose the private underlying evidence.
    assert "credit_memo" not in response.json()
    assert "valuationData" not in response.json()


@pytest.mark.parametrize(
    "uid,role",
    [
        ("unrelated-borrower", UserRole.BORROWER),
        ("unassigned-broker", UserRole.BROKER),
    ],
)
def test_unauthorised_users_cannot_verify_application_audit(
    uid,
    role,
    authenticate,
    approved_application,
):
    with (
        authenticate(uid, role),
        patch(
            "app.main.get_application",
            return_value=approved_application,
        ),
        patch(
            "app.main.verify_application_audit"
        ) as mock_verify,
    ):
        response = client.get(AUDIT_ENDPOINT)

    assert response.status_code == 403

    # The audit service must never run before access is authorised.
    mock_verify.assert_not_called()


def test_nonexistent_application_returns_404(
    authenticate,
):
    with (
        authenticate(
            UNDERWRITER_ID,
            UserRole.UNDERWRITER,
        ),
        patch(
            "app.main.get_application",
            return_value=None,
        ),
        patch(
            "app.main.verify_application_audit"
        ) as mock_verify,
    ):
        response = client.get(AUDIT_ENDPOINT)

    assert response.status_code == 404

    mock_verify.assert_not_called()


def test_unauthenticated_audit_request_is_rejected():
    original_overrides = app.dependency_overrides.copy()

    app.dependency_overrides.clear()

    try:
        with patch(
            "app.main.verify_application_audit"
        ) as mock_verify:
            response = client.get(AUDIT_ENDPOINT)

        assert response.status_code in (401, 403)

        mock_verify.assert_not_called()

    finally:
        app.dependency_overrides.clear()

        app.dependency_overrides.update(original_overrides)


# ---------------------------------------------------------
# Versioned audit evidence verification
# ---------------------------------------------------------


@pytest.fixture
def versioned_record(
    tokenization_record,
    expected_token_data,
):
    """Represent a mortgage using the new evidence format."""

    tokenization_record.update(
        {
            "auditEvidenceVersion": 1,
            "aiDecisionId": "decision-123",
            "valuationId": "valuation-123",
            "tokenCommitment": build_token_commitment(
                expected_token_data
            ),
        }
    )

    return tokenization_record


def test_versioned_mortgage_audit_is_verified(
    approved_application,
    audit_environment,
    versioned_record,
):
    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.VERIFIED

    assert all(
        value is True
        for value in result.checks.model_dump().values()
    )

    audit_environment["mock_evidence"].assert_called_once_with(
        APPLICATION_ID,
        versioned_record["aiDecisionId"],
        versioned_record["valuationId"],
    )


def test_versioned_audit_ignores_new_application_references(
    approved_application,
    audit_environment,
    versioned_record,
):
    """
    Current application references must not replace the original
    evidence selected during tokenization.
    """

    approved_application.aiDecisionId = "newer-decision"
    approved_application.valuationId = "newer-valuation"

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.VERIFIED

    audit_environment["mock_evidence"].assert_called_once_with(
        APPLICATION_ID,
        versioned_record["aiDecisionId"],
        versioned_record["valuationId"],
    )


def test_legacy_audit_ignores_application_references(
    approved_application,
    audit_environment,
):
    """
    Historical records must resolve their evidence uniquely
    rather than trusting newer application references.
    """

    approved_application.aiDecisionId = "newer-decision"
    approved_application.valuationId = "newer-valuation"

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.VERIFIED

    audit_environment["mock_evidence"].assert_called_once_with(
        APPLICATION_ID
    )


@pytest.mark.parametrize(
    "version",
    [
        2,
        0,
        "1",
        True,
    ],
)
def test_unsupported_audit_evidence_version(
    version,
    approved_application,
    audit_environment,
    versioned_record,
):
    versioned_record["auditEvidenceVersion"] = version

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.UNAVAILABLE

    audit_environment["mock_evidence"].assert_not_called()
    audit_environment["mock_web3"].assert_not_called()


@pytest.mark.parametrize(
    "field",
    [
        "aiDecisionId",
        "valuationId",
    ],
)
def test_missing_versioned_evidence_reference(
    field,
    approved_application,
    audit_environment,
    versioned_record,
):
    versioned_record.pop(field)

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.MISMATCH

    audit_environment["mock_evidence"].assert_not_called()
    audit_environment["mock_web3"].assert_not_called()


@pytest.mark.parametrize(
    "field,value",
    [
        ("aiDecisionId", ""),
        ("aiDecisionId", "invalid/document"),
        ("valuationId", None),
        ("valuationId", 123),
    ],
)
def test_invalid_versioned_evidence_reference(
    field,
    value,
    approved_application,
    audit_environment,
    versioned_record,
):
    versioned_record[field] = value

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.MISMATCH

    audit_environment["mock_evidence"].assert_not_called()


def test_missing_referenced_document_is_unavailable(
    approved_application,
    audit_environment,
    versioned_record,
):
    audit_environment["mock_evidence"].side_effect = (
        AuditEvidenceNotFound(
            "Original valuation document missing"
        )
    )

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.UNAVAILABLE

    audit_environment["mock_web3"].assert_not_called()


def test_cross_application_evidence_is_rejected(
    approved_application,
    audit_environment,
    versioned_record,
):
    audit_environment["mock_evidence"].side_effect = (
        AuditEvidenceMismatch(
            "Referenced evidence belongs to another application"
        )
    )

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.MISMATCH

    audit_environment["mock_web3"].assert_not_called()


def test_ambiguous_legacy_evidence_is_unavailable(
    approved_application,
    audit_environment,
):
    audit_environment["mock_evidence"].side_effect = (
        AuditEvidenceAmbiguous(
            "Multiple historical valuations exist"
        )
    )

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.UNAVAILABLE

    audit_environment["mock_web3"].assert_not_called()


def test_incomplete_versioned_metadata_prevents_fallback(
    approved_application,
    audit_environment,
    versioned_record,
):
    """
    Removing the version field must not silently downgrade
    a versioned record to legacy evidence retrieval.
    """

    versioned_record.pop("auditEvidenceVersion")

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.MISMATCH

    audit_environment["mock_evidence"].assert_not_called()


def test_missing_original_token_commitment_is_rejected(
    approved_application,
    audit_environment,
    versioned_record,
):
    versioned_record.pop("tokenCommitment")

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.MISMATCH

    audit_environment["mock_web3"].assert_not_called()


@pytest.mark.parametrize(
    "field,value",
    [
        ("principalCents", 999999),
        ("aprBasisPoints", 900),
        ("termMonths", 120),
        ("applicationHash", DIFFERENT_HASH),
        ("borrowerPublicId", DIFFERENT_HASH),
        ("auditHash", DIFFERENT_HASH),
    ],
)
def test_modified_reserved_commitment_is_detected(
    field,
    value,
    approved_application,
    audit_environment,
    versioned_record,
):
    versioned_record["tokenCommitment"][field] = value

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.MISMATCH

    audit_environment["mock_web3"].assert_not_called()


def test_modified_versioned_credit_memorandum_is_detected(
    approved_application,
    ai_decision,
    audit_environment,
    versioned_record,
):
    ai_decision["credit_memo"]["recommendation"] = (
        "Modified lending evidence"
    )

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.MISMATCH

    assert result.checks.recomputedHashMatchesStored is False


def test_modified_versioned_valuation_is_detected(
    approved_application,
    valuation,
    audit_environment,
    versioned_record,
):
    valuation["valuationPrediction"] = 500000

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.MISMATCH

    assert result.checks.recomputedHashMatchesStored is False


def test_versioned_mortgage_term_tampering_is_detected(
    approved_application,
    audit_environment,
    versioned_record,
):
    approved_application.requestedMortgageTerm = 20

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.MISMATCH

    # The original SHA-256 hash does not directly include the term.
    assert result.checks.recomputedHashMatchesStored is True

    # The original reserved token commitment detects the change
    # before blockchain queries are performed.
    audit_environment["mock_web3"].assert_not_called()


def test_pending_record_with_incorrect_ownership_is_rejected(
    approved_application,
    audit_environment,
):
    audit_environment["mock_record"].return_value = {
        "applicationId": "different-application",
        "status": "PENDING",
    }

    result = verify_application_audit(
        approved_application
    )

    assert result.status == AuditVerificationStatus.MISMATCH

    audit_environment["mock_evidence"].assert_not_called()
    audit_environment["mock_web3"].assert_not_called()
