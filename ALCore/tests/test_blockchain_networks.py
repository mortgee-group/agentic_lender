from types import SimpleNamespace
from unittest.mock import MagicMock

import pytest

from app import blockchain


OWNER = "0x" + "11" * 20
CONTRACT_ADDRESS = "0x" + "22" * 20


@pytest.fixture
def mocked_blockchain(monkeypatch):
    """Provide mocked blockchain connectivity without live transactions."""
    monkeypatch.delenv(
        "BLOCKCHAIN_ALLOW_ANVIL_UNLOCKED",
        raising=False,
    )

    web3 = MagicMock()
    contract = MagicMock()

    web3.eth.chain_id = 31337
    web3.eth.accounts = [OWNER]
    web3.provider.endpoint_uri = "http://127.0.0.1:8545"

    contract.address = CONTRACT_ADDRESS
    contract.functions.owner.return_value.call.return_value = OWNER

    contract.functions.tokenizedApplications.return_value.call.return_value = False

    mint = contract.functions.tokenizeLoan.return_value
    mint.transact.return_value = bytes.fromhex("ab" * 32)

    web3.eth.wait_for_transaction_receipt.return_value = (
        SimpleNamespace(status=1)
    )

    contract.events.LoanTokenized.return_value.process_receipt.return_value = [
        {"args": {"tokenId": 1}}
    ]

    monkeypatch.setattr(blockchain, "get_web3", lambda: web3)
    monkeypatch.setattr(blockchain, "get_loan_contract", lambda w3: contract)

    return web3, contract, mint


def tokenize():
    """Submit synthetic mortgage terms through the tokenization function."""
    return blockchain.tokenize_loan(
        application_hash=b"\x01" * 32,
        principal_cents=25_000_000,
        apr_basis_points=400,
        term_months=300,
        borrower_public_id=b"\x02" * 32,
        audit_hash=b"\x03" * 32,
    )


def test_existing_hardhat_support(mocked_blockchain):
    web3, contract, mint = mocked_blockchain

    result = tokenize()

    assert result["chainId"] == 31337
    assert result["tokenId"] == 1

    mint.transact.assert_called_once_with({"from": OWNER})


def test_trusted_anvil_support(mocked_blockchain, monkeypatch):
    web3, contract, mint = mocked_blockchain

    web3.eth.chain_id = 31338
    web3.provider.endpoint_uri = "http://127.0.0.1:8546"

    monkeypatch.setenv(
        "BLOCKCHAIN_ALLOW_ANVIL_UNLOCKED",
        "true",
    )

    result = tokenize()

    assert result["chainId"] == 31338
    assert result["tokenId"] == 1

    mint.transact.assert_called_once_with({"from": OWNER})


@pytest.mark.parametrize("enabled", [None, "false", "0"])
def test_anvil_without_explicit_permission(
    mocked_blockchain, monkeypatch, enabled
):
    web3, contract, mint = mocked_blockchain

    web3.eth.chain_id = 31338
    web3.provider.endpoint_uri = "http://127.0.0.1:8546"

    if enabled is not None:
        monkeypatch.setenv(
            "BLOCKCHAIN_ALLOW_ANVIL_UNLOCKED",
            enabled,
        )

    with pytest.raises(ValueError, match="Unlocked-account minting"):
        tokenize()

    mint.transact.assert_not_called()


@pytest.mark.parametrize(
    "endpoint",
    [
        "http://192.168.0.164:18546",
        "http://127.0.0.1:8545",
        "https://example.com",
    ],
)
def test_anvil_rejects_unexpected_rpc(
    mocked_blockchain, monkeypatch, endpoint
):
    web3, contract, mint = mocked_blockchain

    web3.eth.chain_id = 31338
    web3.provider.endpoint_uri = endpoint

    monkeypatch.setenv(
        "BLOCKCHAIN_ALLOW_ANVIL_UNLOCKED",
        "true",
    )

    with pytest.raises(ValueError, match="Unlocked-account minting"):
        tokenize()

    mint.transact.assert_not_called()


@pytest.mark.parametrize("chain_id", [1, 137, 11155111, 80002])
def test_unsupported_blockchain_rejected(
    mocked_blockchain, monkeypatch, chain_id
):
    web3, contract, mint = mocked_blockchain

    web3.eth.chain_id = chain_id
    web3.provider.endpoint_uri = "http://127.0.0.1:8546"

    monkeypatch.setenv(
        "BLOCKCHAIN_ALLOW_ANVIL_UNLOCKED",
        "true",
    )

    with pytest.raises(ValueError, match="Unlocked-account minting"):
        tokenize()

    mint.transact.assert_not_called()


@pytest.mark.parametrize("chain_id", [31337, 31338])
def test_owner_must_be_unlocked(
    mocked_blockchain, monkeypatch, chain_id
):
    web3, contract, mint = mocked_blockchain

    web3.eth.chain_id = chain_id
    web3.provider.endpoint_uri = "http://127.0.0.1:8546"
    web3.eth.accounts = []

    monkeypatch.setenv(
        "BLOCKCHAIN_ALLOW_ANVIL_UNLOCKED",
        "true",
    )

    with pytest.raises(
        ValueError,
        match="Contract owner is not an unlocked",
    ):
        tokenize()

    mint.transact.assert_not_called()