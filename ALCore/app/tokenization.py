"""
Coordinate approved mortgage tokenization and Firestore persistence.

Preserve the original lending evidence and blockchain commitment before
submitting a transaction so that uncertain tokenization outcomes can
be recovered without creating duplicate mortgage tokens.
"""

from datetime import datetime, timezone

from fastapi import HTTPException
from google.cloud import firestore
from web3 import Web3

from app.applications import get_application

from app.blockchain import (
    get_loan_contract,
    get_web3,
    prepare_tokenization_data,
    tokenize_loan,
)

from app.evidence import (
    AuditEvidenceError,
    resolve_audit_evidence,
    validate_document_id,
)

from app.firebase import db


AUDIT_EVIDENCE_VERSION = 1


def get_existing_tokenization(
    application_id: str,
) -> dict | None:
    """Retrieve an existing tokenization record."""

    snapshot = (
        db.collection("loanTokenizations")
        .document(application_id)
        .get()
    )

    return snapshot.to_dict() if snapshot.exists else None


def build_token_commitment(
    token_data: dict,
) -> dict:
    """
    Convert the expected blockchain values into a Firestore-safe
    representation.

    These values identify the exact mortgage originally reserved
    for tokenization.
    """

    return {
        "applicationHash": Web3.to_hex(
            token_data["applicationHash"]
        ),
        "principalCents": token_data["principalCents"],
        "aprBasisPoints": token_data["aprBasisPoints"],
        "termMonths": token_data["termMonths"],
        "borrowerPublicId": Web3.to_hex(
            token_data["borrowerPublicId"]
        ),
        "auditHash": Web3.to_hex(
            token_data["auditHash"]
        ),
    }


def reserve_tokenization(
    application_id: str,
    underwriter_id: str,
    evidence,
    token_data: dict,
    chain_id: int,
    contract_address: str,
) -> None:
    """
    Reserve a mortgage before submitting a blockchain transaction.

    Persist the exact evidence references and expected blockchain
    values so that recovery does not depend on selecting evidence
    again after a transaction has been submitted.
    """

    reference = (
        db.collection("loanTokenizations")
        .document(application_id)
    )

    transaction = db.transaction()

    commitment = build_token_commitment(token_data)

    @firestore.transactional
    def reserve(transaction):
        snapshot = reference.get(
            transaction=transaction
        )

        if snapshot.exists:
            raise HTTPException(
                status_code=409,
                detail=(
                    "Application tokenization already exists "
                    "or is in progress"
                ),
            )

        transaction.set(
            reference,
            {
                "applicationId": application_id,
                "status": "PENDING",
                "requestedBy": underwriter_id,
                "createdAt": datetime.now(timezone.utc),

                # Preserve the evidence used for the commitment.
                "auditEvidenceVersion": (
                    AUDIT_EVIDENCE_VERSION
                ),
                "aiDecisionId": evidence.ai_decision_id,
                "valuationId": evidence.valuation_id,

                # Preserve the expected blockchain deployment.
                "chainId": chain_id,
                "contractAddress": contract_address,

                # Preserve the original expected loan values.
                "auditHash": commitment["auditHash"],
                "tokenCommitment": commitment,
            },
        )

    reserve(transaction)


def save_tokenization_result(
    application_id: str,
    result: dict,
    audit_hash: str,
) -> dict:
    """
    Store the confirmed blockchain transaction.

    Update the existing reservation without replacing the
    original evidence references or token commitment.
    """

    record = {
        "applicationId": application_id,
        "status": "COMPLETED",
        "tokenId": result["tokenId"],
        "transactionHash": result["transactionHash"],
        "contractAddress": result["contractAddress"],
        "chainId": result["chainId"],
        "auditHash": audit_hash,
        "completedAt": datetime.now(timezone.utc),
    }

    reference = (
        db.collection("loanTokenizations")
        .document(application_id)
    )

    transaction = db.transaction()

    @firestore.transactional
    def complete(transaction):
        snapshot = reference.get(
            transaction=transaction
        )

        if not snapshot.exists:
            raise HTTPException(
                status_code=409,
                detail="Tokenization reservation not found",
            )

        existing = snapshot.to_dict()

        if existing.get("status") == "COMPLETED":
            # A concurrent recovery may have completed first.
            # Return it only if it identifies the same commitment.
            if (
                existing.get("tokenId") != record["tokenId"]
                or existing.get("transactionHash", "").lower().removeprefix("0x")
                != record["transactionHash"].lower().removeprefix("0x")
                or existing.get("auditHash", "").lower()
                != audit_hash.lower()
                or existing.get("chainId") != record["chainId"]
                or existing.get("contractAddress", "").lower()
                != record["contractAddress"].lower()
            ):
                raise HTTPException(
                    status_code=409,
                    detail="Completed tokenization is inconsistent",
                )

            return existing

        if existing.get("status") != "PENDING":
            raise HTTPException(
                status_code=409,
                detail="Tokenization requires manual review",
            )

        # New reservations must retain the originally reserved hash
        # and blockchain deployment.
        if existing.get("auditEvidenceVersion") == (
            AUDIT_EVIDENCE_VERSION
        ):
            if (
                existing.get("auditHash") != audit_hash
                or existing.get("chainId") != result["chainId"]
                or existing.get("contractAddress", "").lower()
                != result["contractAddress"].lower()
            ):
                raise HTTPException(
                    status_code=409,
                    detail="Tokenization reservation does not match",
                )

        transaction.update(reference, record)

        return {
            **existing,
            **record,
        }

    return complete(transaction)


def find_existing_on_chain(
    application_hash: bytes,
) -> dict | None:
    """
    Locate an existing mortgage token through its indexed
    application hash.

    This operation is read-only and never submits a transaction.
    """

    web3 = get_web3()
    contract = get_loan_contract(web3)

    if not (
        contract.functions
        .tokenizedApplications(application_hash)
        .call()
    ):
        return None

    events = (
        contract.events.LoanTokenized()
        .get_logs(
            from_block=0,
            argument_filters={
                "applicationHash": application_hash,
            },
        )
    )

    if len(events) != 1:
        raise RuntimeError(
            "Cannot uniquely identify the existing loan token"
        )

    event = events[0]

    return {
        "tokenId": event["args"]["tokenId"],
        "transactionHash": Web3.to_hex(
            event["transactionHash"]
        ),
        "contractAddress": contract.address,
        "chainId": web3.eth.chain_id,
    }


def resolve_tokenization_evidence(
    application_id: str,
    application_data: dict,
    existing: dict | None,
):
    """
    Resolve the evidence originally reserved for tokenization.

    New pending records must use their exact stored references.
    Historical records without references may only use evidence
    that can be resolved unambiguously.
    """

    if existing is not None:
        version = existing.get("auditEvidenceVersion")

        if version is not None:
            if (
                type(version) is not int
                or version != AUDIT_EVIDENCE_VERSION
            ):
                raise HTTPException(
                    status_code=409,
                    detail="Unsupported audit evidence version",
                )

            decision_id = existing.get("aiDecisionId")
            valuation_id = existing.get("valuationId")

            validate_document_id(decision_id)
            validate_document_id(valuation_id)

            return resolve_audit_evidence(
                application_id,
                decision_id,
                valuation_id,
            )

    # A legacy pending record must not silently use newer
    # application-level evidence references.
    if existing is not None:
        return resolve_audit_evidence(application_id)

    return resolve_audit_evidence(
        application_id,
        application_data.get("aiDecisionId"),
        application_data.get("valuationId"),
    )


def validate_reserved_commitment(
    existing: dict,
    token_data: dict,
    chain_id: int,
    contract_address: str,
) -> None:
    """
    Verify that current evidence and blockchain configuration
    match the original pending tokenization reservation.
    """

    if existing.get("auditEvidenceVersion") is None:
        # Historical reservations did not preserve a commitment.
        # They require independent on-chain validation instead.
        return

    expected = build_token_commitment(token_data)

    if (
        existing.get("tokenCommitment") != expected
        or existing.get("auditHash") != expected["auditHash"]
    ):
        raise HTTPException(
            status_code=409,
            detail=(
                "Current mortgage evidence does not match "
                "the original tokenization commitment"
            ),
        )

    if (
        existing.get("chainId") != chain_id
        or existing.get("contractAddress", "").lower()
        != contract_address.lower()
    ):
        raise HTTPException(
            status_code=409,
            detail=(
                "Connected blockchain does not match "
                "the original tokenization reservation"
            ),
        )


def validate_on_chain_commitment(
    result: dict,
    token_data: dict,
    web3,
    contract,
) -> None:
    """
    Confirm that an existing blockchain token represents the
    expected mortgage before saving a completed Firestore record.

    Used for both newly minted and recovered mortgage tokens.
    """

    if (
        result["chainId"] != web3.eth.chain_id
        or result["contractAddress"].lower()
        != contract.address.lower()
    ):
        raise HTTPException(
            status_code=409,
            detail="Blockchain token deployment does not match",
        )

    receipt = web3.eth.get_transaction_receipt(
        result["transactionHash"]
    )

    if (
        receipt["status"] != 1
        or receipt.get("to") is None
        or receipt["to"].lower() != contract.address.lower()
        or Web3.to_bytes(hexstr=result["transactionHash"])
        != bytes(receipt["transactionHash"])
    ):
        raise HTTPException(
            status_code=409,
            detail="Blockchain tokenization transaction is invalid",
        )

    # Decode the original minting event from the confirmed receipt.
    events = (
        contract.events.LoanTokenized()
        .process_receipt(receipt)
    )

    matching_events = [
        event for event in events
        if (
            event["address"].lower()
            == contract.address.lower()
            and event["args"]["tokenId"]
            == result["tokenId"]
            and bytes(event["args"]["applicationHash"])
            == bytes(token_data["applicationHash"])
            and bytes(event["args"]["auditHash"])
            == bytes(token_data["auditHash"])
        )
    ]

    if len(events) != 1 or len(matching_events) != 1:
        raise HTTPException(
            status_code=409,
            detail="Original blockchain audit event does not match",
        )

    if not (
        contract.functions
        .tokenizedApplications(
            token_data["applicationHash"]
        )
        .call()
    ):
        raise HTTPException(
            status_code=409,
            detail="Application is not registered on the blockchain",
        )

    loan = (
        contract.functions
        .loans(result["tokenId"])
        .call()
    )

    (
        principal,
        apr,
        term,
        borrower_identifier,
        audit_hash,
        _issued_at,
    ) = loan

    if (
        principal != token_data["principalCents"]
        or apr != token_data["aprBasisPoints"]
        or term != token_data["termMonths"]
        or bytes(borrower_identifier)
        != bytes(token_data["borrowerPublicId"])
        or bytes(audit_hash)
        != bytes(token_data["auditHash"])
    ):
        raise HTTPException(
            status_code=409,
            detail=(
                "Existing blockchain loan does not match "
                "the expected mortgage commitment"
            ),
        )


def tokenize_approved_application(
    application_id: str,
    underwriter_id: str,
) -> dict:
    """
    Tokenize an approved mortgage or recover its original
    confirmed blockchain transaction.
    """

    application = get_application(application_id)

    if application is None:
        raise HTTPException(
            status_code=404,
            detail="Application not found",
        )

    application_data = application.model_dump(
        mode="python"
    )

    existing = get_existing_tokenization(
        application_id
    )

    # A completed record must not trigger another mint or require
    # a fresh evidence lookup.
    if existing is not None:
        if existing.get("applicationId") != application_id:
            raise HTTPException(
                status_code=409,
                detail="Tokenization record ownership does not match",
            )

        if existing.get("status") == "COMPLETED":
            return existing

        if existing.get("status") != "PENDING":
            raise HTTPException(
                status_code=409,
                detail="Application tokenization requires manual review",
            )

    # Resolve and reconstruct the exact expected mortgage values.
    try:
        evidence = resolve_tokenization_evidence(
            application_id,
            application_data,
            existing,
        )

        token_data = prepare_tokenization_data(
            application_id,
            application_data,
            evidence.ai_decision,
            evidence.valuation,
        )

    except (
        AuditEvidenceError,
        ValueError,
        TypeError,
        ArithmeticError,
    ) as error:
        raise HTTPException(
            status_code=409,
            detail=str(error),
        ) from error

    # Obtain the expected deployment before reserving a new
    # tokenization request.
    try:
        web3 = get_web3()
        contract = get_loan_contract(web3)

    except Exception as error:
        raise HTTPException(
            status_code=503,
            detail="Blockchain connection is unavailable",
        ) from error

    if existing is not None:
        validate_reserved_commitment(
            existing,
            token_data,
            web3.eth.chain_id,
            contract.address,
        )

    else:
        reserve_tokenization(
            application_id,
            underwriter_id,
            evidence,
            token_data,
            web3.eth.chain_id,
            contract.address,
        )

    try:
        # A previous request may have minted successfully before
        # its Firestore completion record could be saved.
        recovered = find_existing_on_chain(
            token_data["applicationHash"]
        )

        if recovered is not None:
            result = recovered

        else:
            if existing is not None:
                # Never automatically submit another transaction
                # when an earlier outcome remains uncertain.
                raise HTTPException(
                    status_code=409,
                    detail=(
                        "Tokenization is already pending; "
                        "check its status before retrying"
                    ),
                )

            result = tokenize_loan(
                application_hash=(
                    token_data["applicationHash"]
                ),
                principal_cents=(
                    token_data["principalCents"]
                ),
                apr_basis_points=(
                    token_data["aprBasisPoints"]
                ),
                term_months=token_data["termMonths"],
                borrower_public_id=(
                    token_data["borrowerPublicId"]
                ),
                audit_hash=token_data["auditHash"],
            )

        # Independently confirm the real blockchain commitment
        # before marking the Firestore record as completed.
        validate_on_chain_commitment(
            result,
            token_data,
            web3,
            contract,
        )

        return save_tokenization_result(
            application_id,
            result,
            Web3.to_hex(token_data["auditHash"]),
        )

    except HTTPException:
        raise

    except Exception as error:
        # Preserve PENDING when a blockchain outcome is uncertain.
        raise HTTPException(
            status_code=503,
            detail=(
                "Tokenization could not be confirmed; "
                "check the pending record before retrying"
            ),
        ) from error
