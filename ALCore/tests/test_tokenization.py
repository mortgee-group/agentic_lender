"""
Tests for mortgage tokenization and safe blockchain recovery.

The real tokenization preparation logic remains active while
Firestore and blockchain dependencies are mocked.
"""

from unittest.mock import Mock, patch

import pytest

from fastapi import HTTPException
from web3 import Web3

from app.blockchain import prepare_tokenization_data

from app.evidence import (
    AuditEvidence,
    AuditEvidenceNotFound,
    AuditEvidenceAmbiguous,
    AuditEvidenceMismatch,
)

from app.tokenization import (
    build_token_commitment,
    tokenize_approved_application,
    validate_on_chain_commitment,
)


APPLICATION_ID = "APP-001"
UNDERWRITER_ID = "UNDERWRITER-001"

CONTRACT_ADDRESS = "0x" + "11" * 20
OTHER_CONTRACT_ADDRESS = "0x" + "22" * 20

TRANSACTION_HASH = "0x" + "ab" * 32

CHAIN_ID = 31337


@pytest.fixture
def approved_application():
    """Mock an approved mortgage returned by Firestore."""

    application = Mock()

    application.model_dump.return_value = {
        "lifecycleStatus": "UNDERWRITER_APPROVED",
        "underwriterDecision": "APPROVED",
        "approvedLoanAmount": 250000,
        "approvedAprBasisPoints": 400,
        "interestRateConfirmed": True,
        "requestedMortgageTerm": 30,
        "borrowerId": "BORROWER-001",
        "aiDecisionId": "decision-123",
        "valuationId": "valuation-123",
    }

    return application


@pytest.fixture
def evidence():
    return AuditEvidence(
        ai_decision_id="decision-123",
        valuation_id="valuation-123",
        ai_decision={
            "credit_memo": "Approved mortgage",
        },
        valuation={
            "applicationId": APPLICATION_ID,
            "valuationPrediction": 300000,
        },
    )


@pytest.fixture
def token_data(
    approved_application,
    evidence,
):
    return prepare_tokenization_data(
        APPLICATION_ID,
        approved_application.model_dump(),
        evidence.ai_decision,
        evidence.valuation,
    )


@pytest.fixture
def pending_record(
    token_data,
    evidence,
):
    commitment = build_token_commitment(token_data)

    return {
        "applicationId": APPLICATION_ID,
        "status": "PENDING",
        "auditEvidenceVersion": 1,
        "aiDecisionId": evidence.ai_decision_id,
        "valuationId": evidence.valuation_id,
        "auditHash": commitment["auditHash"],
        "tokenCommitment": commitment,
        "chainId": CHAIN_ID,
        "contractAddress": CONTRACT_ADDRESS,
    }


@pytest.fixture
def blockchain_result():
    return {
        "tokenId": 1,
        "transactionHash": TRANSACTION_HASH,
        "contractAddress": CONTRACT_ADDRESS,
        "chainId": CHAIN_ID,
    }


@pytest.fixture
def mock_dependencies(
    approved_application,
    evidence,
    blockchain_result,
):
    """Mock Firestore and blockchain operations."""

    web3 = Mock()
    web3.eth.chain_id = CHAIN_ID

    contract = Mock()
    contract.address = CONTRACT_ADDRESS

    with (
        patch(
            "app.tokenization.get_application",
            return_value=approved_application,
        ) as get_application,

        patch(
            "app.tokenization.resolve_audit_evidence",
            return_value=evidence,
        ) as resolve,

        patch(
            "app.tokenization.get_existing_tokenization",
            return_value=None,
        ) as existing,

        patch(
            "app.tokenization.reserve_tokenization",
        ) as reserve,

        patch(
            "app.tokenization.get_web3",
            return_value=web3,
        ) as get_web3,

        patch(
            "app.tokenization.get_loan_contract",
            return_value=contract,
        ),

        patch(
            "app.tokenization.find_existing_on_chain",
            return_value=None,
        ) as find_on_chain,

        patch(
            "app.tokenization.tokenize_loan",
            return_value=blockchain_result,
        ) as mint,

        patch(
            "app.tokenization.validate_on_chain_commitment",
        ) as validate,

        patch(
            "app.tokenization.save_tokenization_result",
            return_value={
                "applicationId": APPLICATION_ID,
                "status": "COMPLETED",
                "tokenId": 1,
            },
        ) as save,
    ):
        yield {
            "get_application": get_application,
            "resolve": resolve,
            "existing": existing,
            "reserve": reserve,
            "get_web3": get_web3,
            "find_on_chain": find_on_chain,
            "mint": mint,
            "validate": validate,
            "save": save,
            "web3": web3,
            "contract": contract,
        }


# ---------------------------------------------------------
# Original tokenization scenarios
# ---------------------------------------------------------


def test_successful_tokenization(mock_dependencies):
    result = tokenize_approved_application(
        APPLICATION_ID,
        UNDERWRITER_ID,
    )

    assert result["status"] == "COMPLETED"
    assert result["tokenId"] == 1

    mock_dependencies["reserve"].assert_called_once()
    mock_dependencies["mint"].assert_called_once()
    mock_dependencies["validate"].assert_called_once()
    mock_dependencies["save"].assert_called_once()


def test_completed_tokenization_is_idempotent(
    mock_dependencies,
):
    mock_dependencies["existing"].return_value = {
        "applicationId": APPLICATION_ID,
        "status": "COMPLETED",
        "tokenId": 7,
    }

    result = tokenize_approved_application(
        APPLICATION_ID,
        UNDERWRITER_ID,
    )

    assert result["tokenId"] == 7

    mock_dependencies["mint"].assert_not_called()
    mock_dependencies["resolve"].assert_not_called()
    mock_dependencies["get_web3"].assert_not_called()


def test_missing_application_is_rejected(
    mock_dependencies,
):
    mock_dependencies[
        "get_application"
    ].return_value = None

    with pytest.raises(HTTPException) as error:
        tokenize_approved_application(
            "MISSING",
            UNDERWRITER_ID,
        )

    assert error.value.status_code == 404

    mock_dependencies["mint"].assert_not_called()


def test_unapproved_application_is_rejected(
    approved_application,
    mock_dependencies,
):
    approved_application.model_dump.return_value[
        "lifecycleStatus"
    ] = "AI_DELIBERATED"

    with pytest.raises(HTTPException) as error:
        tokenize_approved_application(
            APPLICATION_ID,
            UNDERWRITER_ID,
        )

    assert error.value.status_code == 409

    mock_dependencies["mint"].assert_not_called()


def test_missing_ai_decision_is_rejected(
    mock_dependencies,
):
    mock_dependencies["resolve"].side_effect = (
        AuditEvidenceNotFound(
            "AI credit memorandum is missing"
        )
    )

    with pytest.raises(HTTPException) as error:
        tokenize_approved_application(
            APPLICATION_ID,
            UNDERWRITER_ID,
        )

    assert error.value.status_code == 409

    mock_dependencies["mint"].assert_not_called()


def test_missing_valuation_is_rejected(
    mock_dependencies,
):
    mock_dependencies["resolve"].side_effect = (
        AuditEvidenceNotFound(
            "Property valuation is missing"
        )
    )

    with pytest.raises(HTTPException) as error:
        tokenize_approved_application(
            APPLICATION_ID,
            UNDERWRITER_ID,
        )

    assert error.value.status_code == 409

    mock_dependencies["mint"].assert_not_called()


def test_existing_pending_request_does_not_mint_again(
    mock_dependencies,
    pending_record,
):
    mock_dependencies[
        "existing"
    ].return_value = pending_record

    with pytest.raises(HTTPException) as error:
        tokenize_approved_application(
            APPLICATION_ID,
            UNDERWRITER_ID,
        )

    assert error.value.status_code == 409

    mock_dependencies["mint"].assert_not_called()
    mock_dependencies["reserve"].assert_not_called()


def test_recover_existing_on_chain_token(
    mock_dependencies,
    pending_record,
    blockchain_result,
):
    mock_dependencies[
        "existing"
    ].return_value = pending_record

    mock_dependencies[
        "find_on_chain"
    ].return_value = blockchain_result

    tokenize_approved_application(
        APPLICATION_ID,
        UNDERWRITER_ID,
    )

    mock_dependencies["mint"].assert_not_called()
    mock_dependencies["validate"].assert_called_once()
    mock_dependencies["save"].assert_called_once()


def test_blockchain_failure_keeps_pending_record(
    mock_dependencies,
):
    mock_dependencies["mint"].side_effect = (
        ConnectionError("Blockchain unavailable")
    )

    with pytest.raises(HTTPException) as error:
        tokenize_approved_application(
            APPLICATION_ID,
            UNDERWRITER_ID,
        )

    assert error.value.status_code == 503

    mock_dependencies["reserve"].assert_called_once()
    mock_dependencies["save"].assert_not_called()


# ---------------------------------------------------------
# Original evidence protection
# ---------------------------------------------------------


def test_new_tokenization_reserves_exact_evidence(
    mock_dependencies,
    evidence,
    token_data,
):
    tokenize_approved_application(
        APPLICATION_ID,
        UNDERWRITER_ID,
    )

    mock_dependencies["resolve"].assert_called_once_with(
        APPLICATION_ID,
        evidence.ai_decision_id,
        evidence.valuation_id,
    )

    mock_dependencies["reserve"].assert_called_once_with(
        APPLICATION_ID,
        UNDERWRITER_ID,
        evidence,
        token_data,
        CHAIN_ID,
        CONTRACT_ADDRESS,
    )


def test_pending_tokenization_uses_reserved_references(
    mock_dependencies,
    pending_record,
    blockchain_result,
    approved_application,
):
    # Current application references must not replace the
    # originally reserved evidence identifiers.
    approved_application.model_dump.return_value[
        "valuationId"
    ] = "newer-valuation"

    mock_dependencies[
        "existing"
    ].return_value = pending_record

    mock_dependencies[
        "find_on_chain"
    ].return_value = blockchain_result

    tokenize_approved_application(
        APPLICATION_ID,
        UNDERWRITER_ID,
    )

    mock_dependencies["resolve"].assert_called_once_with(
        APPLICATION_ID,
        pending_record["aiDecisionId"],
        pending_record["valuationId"],
    )


@pytest.mark.parametrize(
    "evidence_error",
    [
        AuditEvidenceAmbiguous("Multiple valuations"),
        AuditEvidenceMismatch("Incorrect evidence ownership"),
    ],
)
def test_invalid_evidence_prevents_tokenization(
    evidence_error,
    mock_dependencies,
):
    mock_dependencies[
        "resolve"
    ].side_effect = evidence_error

    with pytest.raises(HTTPException) as error:
        tokenize_approved_application(
            APPLICATION_ID,
            UNDERWRITER_ID,
        )

    assert error.value.status_code == 409

    mock_dependencies["reserve"].assert_not_called()
    mock_dependencies["mint"].assert_not_called()


def test_modified_reserved_evidence_prevents_recovery(
    mock_dependencies,
    pending_record,
    evidence,
):
    mock_dependencies[
        "existing"
    ].return_value = pending_record

    evidence.ai_decision["credit_memo"] = (
        "Modified credit memorandum"
    )

    with pytest.raises(HTTPException) as error:
        tokenize_approved_application(
            APPLICATION_ID,
            UNDERWRITER_ID,
        )

    assert error.value.status_code == 409

    mock_dependencies["mint"].assert_not_called()
    mock_dependencies["find_on_chain"].assert_not_called()
    mock_dependencies["save"].assert_not_called()


@pytest.mark.parametrize(
    "field,value",
    [
        ("chainId", 1),
        ("contractAddress", OTHER_CONTRACT_ADDRESS),
    ],
)
def test_incorrect_reserved_deployment_prevents_recovery(
    field,
    value,
    mock_dependencies,
    pending_record,
):
    pending_record[field] = value

    mock_dependencies[
        "existing"
    ].return_value = pending_record

    with pytest.raises(HTTPException) as error:
        tokenize_approved_application(
            APPLICATION_ID,
            UNDERWRITER_ID,
        )

    assert error.value.status_code == 409

    mock_dependencies["mint"].assert_not_called()
    mock_dependencies["save"].assert_not_called()


def test_invalid_recovered_commitment_is_not_saved(
    mock_dependencies,
    pending_record,
    blockchain_result,
):
    mock_dependencies[
        "existing"
    ].return_value = pending_record

    mock_dependencies[
        "find_on_chain"
    ].return_value = blockchain_result

    mock_dependencies["validate"].side_effect = (
        HTTPException(
            status_code=409,
            detail="Blockchain commitment does not match",
        )
    )

    with pytest.raises(HTTPException) as error:
        tokenize_approved_application(
            APPLICATION_ID,
            UNDERWRITER_ID,
        )

    assert error.value.status_code == 409

    mock_dependencies["mint"].assert_not_called()
    mock_dependencies["save"].assert_not_called()


def test_legacy_pending_record_can_be_recovered(
    mock_dependencies,
    blockchain_result,
):
    mock_dependencies["existing"].return_value = {
        "applicationId": APPLICATION_ID,
        "status": "PENDING",
    }

    mock_dependencies[
        "find_on_chain"
    ].return_value = blockchain_result

    tokenize_approved_application(
        APPLICATION_ID,
        UNDERWRITER_ID,
    )

    mock_dependencies["resolve"].assert_called_once_with(
        APPLICATION_ID
    )

    mock_dependencies["validate"].assert_called_once()
    mock_dependencies["mint"].assert_not_called()
    mock_dependencies["save"].assert_called_once()


def test_blockchain_unavailable_before_reservation(
    mock_dependencies,
):
    mock_dependencies["get_web3"].side_effect = (
        ConnectionError("Blockchain unavailable")
    )

    with pytest.raises(HTTPException) as error:
        tokenize_approved_application(
            APPLICATION_ID,
            UNDERWRITER_ID,
        )

    assert error.value.status_code == 503

    mock_dependencies["reserve"].assert_not_called()
    mock_dependencies["mint"].assert_not_called()


# ---------------------------------------------------------
# Actual on-chain commitment comparison logic
# ---------------------------------------------------------


@pytest.fixture
def commitment_environment(
    token_data,
    blockchain_result,
):
    web3 = Mock()
    web3.eth.chain_id = CHAIN_ID

    contract = Mock()
    contract.address = CONTRACT_ADDRESS

    receipt = {
        "status": 1,
        "to": CONTRACT_ADDRESS,
        "transactionHash": Web3.to_bytes(
            hexstr=TRANSACTION_HASH
        ),
    }

    event = {
        "address": CONTRACT_ADDRESS,
        "args": {
            "tokenId": blockchain_result["tokenId"],
            "applicationHash": token_data["applicationHash"],
            "auditHash": token_data["auditHash"],
        },
    }

    loan = [
        token_data["principalCents"],
        token_data["aprBasisPoints"],
        token_data["termMonths"],
        token_data["borrowerPublicId"],
        token_data["auditHash"],
        123456,
    ]

    web3.eth.get_transaction_receipt.return_value = (
        receipt
    )

    contract.events.LoanTokenized.return_value.process_receipt.return_value = [
        event
    ]

    contract.functions.tokenizedApplications.return_value.call.return_value = (
        True
    )

    contract.functions.loans.return_value.call.return_value = (
        loan
    )

    return {
        "web3": web3,
        "contract": contract,
        "receipt": receipt,
        "event": event,
        "loan": loan,
    }


def test_valid_on_chain_commitment(
    commitment_environment,
    blockchain_result,
    token_data,
):
    env = commitment_environment

    validate_on_chain_commitment(
        blockchain_result,
        token_data,
        env["web3"],
        env["contract"],
    )

    env["contract"].functions.tokenizeLoan.assert_not_called()


@pytest.mark.parametrize(
    "index,value",
    [
        (0, 999999),
        (1, 900),
        (2, 120),
        (3, Web3.keccak(text="incorrect-borrower")),
        (4, Web3.keccak(text="incorrect-audit-hash")),
    ],
)
def test_incorrect_on_chain_commitment_is_rejected(
    index,
    value,
    commitment_environment,
    blockchain_result,
    token_data,
):
    env = commitment_environment

    env["loan"][index] = value

    with pytest.raises(HTTPException) as error:
        validate_on_chain_commitment(
            blockchain_result,
            token_data,
            env["web3"],
            env["contract"],
        )

    assert error.value.status_code == 409


def test_failed_transaction_receipt_is_rejected(
    commitment_environment,
    blockchain_result,
    token_data,
):
    env = commitment_environment

    env["receipt"]["status"] = 0

    with pytest.raises(HTTPException) as error:
        validate_on_chain_commitment(
            blockchain_result,
            token_data,
            env["web3"],
            env["contract"],
        )

    assert error.value.status_code == 409


def test_incorrect_event_audit_hash_is_rejected(
    commitment_environment,
    blockchain_result,
    token_data,
):
    env = commitment_environment

    env["event"]["args"]["auditHash"] = (
        Web3.keccak(text="modified-evidence")
    )

    with pytest.raises(HTTPException) as error:
        validate_on_chain_commitment(
            blockchain_result,
            token_data,
            env["web3"],
            env["contract"],
        )

    assert error.value.status_code == 409


def test_missing_application_registry_entry_is_rejected(
    commitment_environment,
    blockchain_result,
    token_data,
):
    env = commitment_environment

    env[
        "contract"
    ].functions.tokenizedApplications.return_value.call.return_value = False

    with pytest.raises(HTTPException) as error:
        validate_on_chain_commitment(
            blockchain_result,
            token_data,
            env["web3"],
            env["contract"],
        )

    assert error.value.status_code == 409
