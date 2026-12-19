# Blockchain Deployment

AL-Core supports two Ethereum-compatible development networks:

| Network | Chain ID | RPC endpoint |
|---|---|---|
| Hardhat | 31337 | http://127.0.0.1:8545 |
| Anvil | 31338 | http://127.0.0.1:8546 |

## Private Blockchain Environment

The persistent Anvil blockchain runs on a private Linux server using Docker. Access is secured through an SSH tunnel. The RPC endpoint is not publicly accessible.

The Docker Compose configuration allows developers to deploy their own independent Anvil environment.

Independent deployments do not share contracts, tokens, transactions or audit history, even when using identical chain IDs and contract addresses.

Applications previously tokenized on another blockchain may remain visible in the shared Firestore database, but their on-chain records will not exist on the new blockchain.
Audit verification may therefore return UNAVAILABLE or MISMATCH.

## Start Anvil

From the blockchain directory on a Docker-enabled host:

```bash
docker compose up -d
docker compose exec -u 0 anvil chown 1000:1000 /data
```

For remote access, establish an authorised SSH tunnel:

```bash
ssh -N -L 127.0.0.1:8546:127.0.0.1:18546 user@server
```

## Deploy LoanNote

```bash
npx hardhat ignition deploy ignition/modules/LoanNote.ts --network anvil --deployment-id anvil-31338
```

Deploy once per blockchain instance and preserve the deployment records.

## AL-Core Configuration

- `BLOCKCHAIN_RPC_URL=http://127.0.0.1:8546`
- `LOAN_NOTE_CONTRACT_ADDRESS=<deployed contract address>`
- `BLOCKCHAIN_ALLOW_ANVIL_UNLOCKED=true`

## Persistence and Security

Blockchain state is saved every five seconds in a persistent Docker volume and restored upon restart.

Do not delete the storage volume, expose the RPC endpoint publicly or use real funds or applicant data.

Preserve historical tokenization records and do not overwrite them when switching blockchain environments.

## Verification

Mortgage tokenization, audit integrity, authorisation and AL-Core reconnection were successfully tested.

Audit verification remained VERIFIED after restarting Anvil and reconnecting AL-Core.