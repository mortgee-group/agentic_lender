# AL-Core Backend

AL-Core is the Python/FastAPI backend of the Agentic Lender project. It provides the API, authentication, database and blockchain integration used by AL-Mobile, AL-Web and AL-AI.

## Features

- Firebase Authentication, user profiles and role-based access control (RBAC).
- Mortgage application creation, automatic broker assignment, ownership and assignment checks.
- Standalone borrower property price estimates using AL-AI's existing Random Forest model.
- AI property assessment, affordability analysis and multi-agent underwriting, with lending evidence stored in Cloud Firestore.
- Collateral assessment retrieval and portfolio stress testing.
- Human underwriter decisions and automatic tokenization of approved mortgages.
- Blockchain tokenization retrieval and read-only audit verification.
- Simulated funding and settlement/closure of mortgages.
- Application-based messaging between borrowers and staff.
- Borrower support requests and reviews, including authorised retrieval.
- Persistent Anvil development blockchain, with local Hardhat support retained.
- Browser access for local AL-Web development and the approved Firebase Hosting staging origin.

AL-Core is a university development prototype. Mortgage funding and settlement are simulated. Use synthetic data only.

## Getting Started

### Prerequisites

- Python 3.12
- Git
- Google Cloud CLI and authorised access to the shared Firebase project (for local backend development)
- Node.js and npm (for blockchain development and contract deployment)
- Docker with Docker Compose (if hosting a persistent Anvil node)
- AL-AI's dependencies and local Ollama/cloud LLM configuration (for AI-dependent operations)

### 1. Clone the repository

```powershell
git clone https://github.com/mortgee-group/agentic_lender.git
Set-Location agentic_lender\ALCore
```

### 2. Create and activate the Python environment

```powershell
py -3.12 -m venv .venv
.\.venv\Scripts\Activate.ps1
python -m pip install -r requirements.txt
```

For Windows CMD, activate using `.venv\Scripts\activate.bat`. Alternatively, run Python directly using `.\.venv\Scripts\python.exe`.

Run backend commands from the `ALCore` directory, using its own virtual environment rather than AL-AI's environment.

### 3. Configure Firebase

The backend uses Firebase Authentication and Cloud Firestore in the shared development project.

For authorised local development, configure Application Default Credentials:

```powershell
gcloud auth application-default login
gcloud config set project agentic-lender-8ad70
gcloud auth application-default set-quota-project agentic-lender-8ad70
```

Keep service account files, credentials, API keys and private invitation codes out of Git. Firebase client security rules and project IAM must restrict unauthorised direct database access and role changes.

Frontend developers do not need backend Google Cloud credentials to use an accessible deployed API.

### 4. Start AL-AI

Run AL-AI using its own Python environment and configuration. See the [AL-AI README](../ALAI/README.md).

For example, from `ALAI`, with its environment activated:

```powershell
python -m uvicorn app.main:app --host 127.0.0.1 --port 8001
```

Start Ollama and configure the required cloud LLM credentials according to AL-AI's instructions. The project brief requires at least two cloud-based LLM APIs together with a locally hosted Ollama model. Verify the active AL-AI configuration separately; AL-Core delegates inference and does not select the committee models. A separate AL-AI Cloud Run deployment is not required for local development.

### 5. Start AL-Core

From `ALCore`, with its environment activated:

```powershell
$env:AI_SERVICE_URL = "http://127.0.0.1:8001"
python -m uvicorn app.main:app --reload --host 127.0.0.1 --port 8000
```

Configure the blockchain environment variables described below in the same terminal before starting AL-Core if blockchain operations are required.

- Swagger/OpenAPI: http://127.0.0.1:8000/docs
- Health check: http://127.0.0.1:8000/health
- AL-AI Swagger: http://127.0.0.1:8001/docs (if started as above)

The AL-Core health endpoint confirms API availability; a successful health response alone does not establish that Firebase, AL-AI and blockchain operations are all functional.

## Authentication and User Profiles

Protected endpoints require a Firebase ID token:

```http
Authorization: Bearer <FIREBASE_ID_TOKEN>
```

The backend verifies the token through the Firebase Admin SDK, retrieves the user's Firestore profile and applies role and application-level permission checks.

User profiles are stored in the `users` collection, with the Firebase UID as the document ID. UID and email are obtained from the verified identity, not trusted from the request body.

| Role | Permissions |
|---|---|
| Borrower | Create and retrieve own applications, request standalone property estimates, exchange authorised application messages, submit and retrieve own support requests and reviews |
| Broker | Access assigned applications, perform assessments and retrieve collateral evidence, exchange authorised application messages |
| Underwriter | Access applications, perform assessments and underwriting, retrieve AI decisions, make lending decisions, tokenize, fund and close eligible mortgages, run portfolio simulations |

RBAC is implemented in `app/permissions.py`. Application ownership and assignment are enforced separately.

### Registration

User registration is performed through Firebase Authentication, followed by profile creation through `POST /users/me`.

Example borrower registration payload:

```json
{
  "first_name": "Test",
  "last_name": "Borrower",
  "role": "borrower"
}
```

Broker and underwriter registration requires an additional `invitation_code` field. AL-Core validates the code before assigning the requested role.

| Role | Invitation code |
|---|---|
| Borrower | Not required |
| Broker | `broker_code` |
| Underwriter | `underwriter_code` |

Example broker registration payload:

```json
{
  "first_name": "Test",
  "last_name": "Broker",
  "role": "broker",
  "invitation_code": "broker_code"
}
```

Missing, incorrect or mismatched invitation codes are rejected.
Existing profiles cannot be overwritten through registration.
Invitation codes are not stored in Firestore or returned in successful registration responses.

Fixed invitation codes are used to simplify staff registration during the demonstration.

This simplified mechanism is intended for synthetic demonstration data only.
A production implementation would require secure, administrator-issued, single-use and expiring invitations.

See [Staff invitations](docs/STAFF_INVITATIONS.md).

### Testing in Swagger

1. Obtain a Firebase ID token for a synthetic development account.
2. Open `/docs` and click **Authorize**.
3. Paste the token without the `Bearer` prefix.
4. Click **Authorize**, then **Close**.
5. Select an endpoint and click **Try it out**.

A missing or invalid token returns HTTP 401. Missing profiles or insufficient permissions on role-protected endpoints return HTTP 403. Refresh expired tokens through the client. Never share ID tokens or passwords.

## Main API Endpoints

The generated Swagger documentation is the authoritative reference for request bodies, response schemas and the complete route list. In the table, `{id}` represents an application ID unless otherwise indicated.

| Method | Endpoint | Access | Purpose |
|---|---|---|---|
| GET | `/health` | Public | API health check |
| GET | `/auth/me` | Authenticated | Retrieve Firebase UID |
| GET | `/users/me` | Authenticated | Retrieve own user profile |
| POST | `/users/me` | Authenticated | Register a profile, subject to registration rules |
| GET | `/borrower/dashboard` | Borrower | Check borrower access |
| GET | `/broker/dashboard` | Broker | Check broker access |
| GET | `/underwriter/dashboard` | Underwriter | Check underwriter access |
| POST | `/property-valuations` | Borrower | Standalone Random Forest property estimate in EUR |
| POST | `/applications` | Borrower | Submit mortgage application |
| GET | `/applications` | All three roles | List accessible applications |
| GET | `/applications/{id}` | All three roles | Retrieve accessible application |
| POST | `/applications/{id}/appraisal-payment` | Owning borrower | Create or resume sandbox payment |
| POST | `/applications/{id}/appraisal-payment/verify` | Owning borrower | Verify payment with Stripe |
| GET | `/applications/{id}/appraisal-payment` | All three roles | Retrieve authorised payment status |
| POST | `/applications/{id}/assess` | Assigned broker, underwriter | AI assessment and valuation persistence after confirmed fee |
| GET | `/applications/{id}/collateral-assessment` | Assigned broker, underwriter | Retrieve saved collateral evidence |
| POST | `/applications/{id}/underwrite` | Underwriter | Run and persist AI underwriting |
| GET | `/applications/{id}/ai-decision` | Underwriter | Retrieve saved AI decision |
| PATCH | `/applications/{id}/decision` | Underwriter | Record human decision and attempt tokenization on approval |
| POST | `/applications/{id}/tokenize` | Underwriter | Tokenize an approved mortgage |
| GET | `/applications/{id}/tokenization` | All three roles | Retrieve authorised tokenization metadata |
| GET | `/applications/{id}/audit/verify` | All three roles | Verify authorised lending evidence against the blockchain |
| POST | `/applications/{id}/fund` | Underwriter | Record simulated mortgage funding |
| POST | `/applications/{id}/close` | Underwriter | Record simulated settlement and closure |
| POST | `/portfolio/stress-test` | Underwriter | Run a read-only portfolio scenario |
| GET | `/applications/{id}/contacts` | Eligible participant | Retrieve available messaging contacts |
| POST | `/applications/{id}/conversations` | Eligible participant | Create or retrieve a conversation |
| GET | `/conversations` | Eligible participant | Retrieve own conversation inbox |
| GET | `/conversations/{conversation_id}` | Eligible participant | Retrieve conversation metadata |
| POST | `/conversations/{conversation_id}/messages` | Eligible participant | Send a message |
| GET | `/conversations/{conversation_id}/messages` | Eligible participant | Retrieve paginated message history |
| POST | `/support-requests` | Borrower | Submit a support request |
| GET | `/support-requests` | Borrower | List own support requests |
| GET | `/support-requests/{request_id}` | Borrower | Retrieve own support request |
| POST | `/reviews` | Borrower | Submit a rating and optional comment |
| GET | `/reviews` | Borrower | List own reviews |
| GET | `/reviews/{review_id}` | Borrower | Retrieve own review |

Messaging permits the borrower and assigned broker, or the borrower and deciding underwriter after the formal human decision. Portfolio-wide application visibility does not grant underwriters access to private conversations. Messaging uses REST with client polling; it does not implement WebSockets. See [Messaging API](docs/MESSAGING_API.md).

## AI Integration

AL-Core calls AL-AI server-to-server through `app/ai_client.py`. Set `AI_SERVICE_URL` to the reachable AL-AI base URL.

- **Standalone valuation:** `POST /property-valuations` accepts only `county`, `floor_area`, `bedrooms`, `bathrooms`, `year_built`, `property_type` and `ber_rating`. It reuses AL-AI's RF prediction endpoint and returns an EUR estimate without creating an application or saving valuation evidence.
- **Mortgage assessment:** performs the combined property valuation and affordability analysis described below, storing the assessment evidence without advancing the lifecycle.
- **Underwriting:** runs multi-agent underwriting and saves the AI decision, memorandum and reasoning evidence. The final lending decision remains with the human underwriter.
- **Collateral assessment and portfolio stress testing:** provide saved assessment details and read-only portfolio scenario analysis.

Errors from unavailable or invalid upstream services are handled by AL-Core. For supported inputs, validation and response contracts, consult the integration guides below.

### Broker property and affordability assessment

The AL-Web **Run property assessment** action corresponds to the following backend contract:

```text
POST /applications/{application_id}/assess
  -> app.main.assess_mortgage_application
  -> app.ai_client.assess_application
  -> POST {AI_SERVICE_URL}/api/v1/ai/assess
  -> app.applications.save_valuation
```

The request requires a Firebase ID token but no JSON body. AL-Core retrieves the application from Firestore, verifies that the caller is its assigned broker or an underwriter, and requires lifecycle status `APPLIED`. AL-Core forwards stored income, existing debt liabilities, deposit, requested mortgage term, asking price and property characteristics. The caller does not submit replacement financial inputs.

The assessment combines the ML property estimate (collateral value) with affordability metrics. AL-AI's assessment response can include:

| Field | Meaning |
|---|---|
| `predicted_value` | Estimated market value (EUR) |
| `overvaluation_pct` | Asking-price overvaluation percentage |
| `ltv` | Loan-to-value indicator |
| `dti` | Debt-to-income indicator |
| `stress_tested_repayment` | Indicative monthly stressed repayment |
| `max_borrowing_capacity` | Indicative maximum borrowing capacity |
| `ecb_benchmark_rate` | Benchmark rate, when returned |
| `stress_test_rate` | Rate used in the stress calculation, when returned |

AL-Core returns the assessment response and transactionally stores the prediction, property details, available whitelisted numeric metrics and timestamp in `valuations`. The application receives the new `valuationId` and `updatedAt`; it remains `APPLIED`. The saved evidence can then be read by the assigned broker or underwriter using `GET /applications/{application_id}/collateral-assessment` without rerunning AL-AI. Legacy valuations without saved metrics show unavailable values.

Assessment is distinct from the borrower-only `POST /property-valuations` (standalone RF estimate with no persistence) and the underwriter-only `POST /applications/{application_id}/underwrite` (full committee deliberation following an existing assessment). Underwriting persists the credit memo and reasoning trails, updates application indicators and transitions the application to `AI_DELIBERATED`. Neither assessment nor AI underwriting itself grants human approval or mints a token.

Assessment returns HTTP 401/403 for authentication or authorisation failure, 404 for a missing application, 409 for a disallowed lifecycle state, 503 for connectivity failure, and 502 for an upstream HTTP error. The exact upstream calculation formulas belong to AL-AI; AL-Core consumes and stores its outputs.

## Mortgage Application Lifecycle

Approved mortgage workflow:

```text
APPLIED
   |
   | Property assessment, then AI underwriting
   v
AI_DELIBERATED
   |
   | Human underwriter approval
   v
UNDERWRITER_APPROVED
   |
   | Successful tokenization, then simulated funding
   v
FUNDED
   |
   | Simulated settlement
   v
CLOSED
```

- A human rejection transitions directly from `AI_DELIBERATED` to `CLOSED` without tokenization or funding.
- The human approval is persisted before automatic tokenization is attempted.
- Funding requires an approved application with a stored `COMPLETED` tokenization record. It does not perform a fresh on-chain audit verification; use the audit endpoint independently.
- Closure requires a funded, approved application.
- Invalid or repeated lifecycle transitions are rejected rather than silently modifying historical records.
- Funding and closure do not transfer real money.

The Stripe sandbox appraisal fee must be verified as paid before any new property assessment. Payment status is separate from application lifecycle status and does not fund the mortgage. AL-Mobile initiates checkout and requests verification after payment. Configure Stripe test credentials and the fee using the [Appraisal payment API](docs/APPRAISAL_PAYMENT_API.md). Live sandbox and frontend integration remain to be verified.

See [Application lifecycle](docs/APPLICATION_LIFECYCLE.md).

## Cloud Firestore

Firebase initialisation is implemented in `app/firebase.py`. Persistence and validation are handled within the authorised backend.

| Collection / data | Purpose |
|---|---|
| `users` | User profiles and server-assigned roles |
| `applications` | Mortgage details, borrower ownership, automatic broker assignment, lifecycle and linked evidence |
| `valuations` | Saved property assessment evidence |
| `aiDecisions` | AI underwriting results, memoranda and reasoning evidence |
| `loanTokenizations` | Token and transaction references, chain/contract identity and audit hash |
| `conversations` and nested `messages` | Authorised borrower/staff communications |
| `supportRequests` | Borrower support submissions |
| `reviews` | Borrower feedback and ratings |

The Firestore application document ID is returned as `applicationId` by the API. Example application document (illustrative, not a complete schema):

```json
{
  "borrowerId": "synthetic-borrower-001",
  "brokerId": "synthetic-broker-001",
  "householdAnnualGrossIncome": 75000,
  "existingDebtLiabilities": 10000,
  "deposit": 70000,
  "requestedMortgageTerm": 30,
  "sellerAskingPrice": 350000,
  "property": {
    "county": "Kilkenny",
    "floor_area": 115,
    "bedrooms": 3,
    "bathrooms": 2,
    "year_built": 2010,
    "property_type": "SEMI_DETACHED",
    "ber_rating": "B2"
  },
  "lifecycleStatus": "APPLIED"
}
```

At submission, AL-Core calculates the requested loan amount and initial asking-price-based LTV, then assigns the broker with the fewest non-closed applications (UID breaks ties). If no broker exists, creation returns 503. The backend records timestamps, exact valuation and AI decision references, assessment and decision results, and funding/closure metadata as the application progresses. Saved application status is retrieved through authenticated REST API calls. The current model does not include dedicated metadata for uploaded or OCR-captured source documents; no original document files are stored.

Assessment and underwriting persistence protect historical lending evidence from replacement after the relevant lifecycle transitions. Related database updates use batches or transactions where required.

## Blockchain Integration

AL-Core uses Web3.py to interact with the Solidity `LoanNote` non-transferable ERC-721 contract. Approved mortgages are represented by tokens containing principal in euro cents, APR in basis points (the current prototype approval uses a fixed 400 bps), term in months, a hashed borrower identifier and the audit hash. AL-Core generates a SHA-256 digest from the credit memorandum, complete saved valuation document and human underwriter approval, and commits it on-chain. Firestore retains transaction metadata, evidence references and the hash; the original lending documents are not published on-chain.

Supported development options:

| Network | Chain ID | RPC endpoint on development machine |
|---|---:|---|
| Local Hardhat | 31337 | `http://127.0.0.1:8545` |
| Persistent Anvil | 31338 | `http://127.0.0.1:8546` |

### Persistent Anvil

The Docker Compose configuration at `blockchain/docker-compose.yml` uses a pinned Foundry image, a named volume and periodic state persistence. It is intended for a private development environment, not a public blockchain or a production network.

On the machine hosting the node, from `ALCore`:

```sh
docker compose -f blockchain/docker-compose.yml up -d
docker compose -f blockchain/docker-compose.yml exec -u 0 anvil chown 1000:1000 /data
```

Ensure the mounted state directory is writable by the Anvil container and verify state persistence before using it. The Compose configuration publishes the RPC to host loopback on port 18546. For a remote host, access it through an SSH tunnel:

```powershell
ssh -N -o ExitOnForwardFailure=yes -L 127.0.0.1:8546:127.0.0.1:18546 <user>@<anvil-host>
```

For local Docker hosting, the published port is 18546; provide the corresponding local forwarding to port 8546 if using the configured Anvil network and unlocked development minting.

Deploy the contract to a new Anvil chain once (not on every restart). From `ALCore/blockchain`:

```powershell
npm ci
npx hardhat ignition deploy ignition/modules/LoanNote.ts --network anvil --deployment-id anvil-31338
```

Use the deployed address in the AL-Core environment. From `ALCore`, before starting the API:

```powershell
$env:BLOCKCHAIN_RPC_URL = "http://127.0.0.1:8546"
$env:LOAN_NOTE_CONTRACT_ADDRESS = "<deployed LoanNote address>"
$env:BLOCKCHAIN_ALLOW_ANVIL_UNLOCKED = "true"
```

Unlocked accounts are permitted only for supported development network configurations. Do not expose the development RPC publicly or use it for real funds.

Keep the existing volume and deployment records. Do not run `docker compose down -v` if you need to preserve the chain. For exact setup, permissions and verification steps, see [Blockchain deployment](docs/BLOCKCHAIN_DEPLOYMENT.md).

### Audit verification

`GET /applications/{application_id}/audit/verify` compares the original lending evidence, its stored hash and available on-chain transaction/contract evidence.

- `VERIFIED` means the verification checks succeeded.
- `UNAVAILABLE` means required evidence or blockchain information could not be resolved; verification cannot be established.
- `MISMATCH` means verification detected inconsistent evidence.
- `NOT_TOKENIZED` and `PENDING` identify applications without completed tokenization.

A Firestore tokenization status of `COMPLETED` is not proof that the original transaction can still be verified. Restarting an ephemeral Hardhat node can lose its history. Persistent Anvil prevents routine development-machine restarts from resetting the remote chain, provided its state is retained.

Each independently hosted Anvil instance has its own chain history. Matching chain IDs or contract addresses do not make separately deployed networks share transactions. Applications tokenized against another node must be verified against their original blockchain and contract; do not overwrite historical references or remint simply to repair a verification failure.

## Frontend Integration and CORS

Both AL-Mobile and AL-Web authenticate using Firebase and send Firebase ID tokens to AL-Core.

The configured browser origins are:

- `http://localhost:5173`
- `http://127.0.0.1:5173`
- `https://agentic-lender-8ad70.web.app`

AL-Web uses the approved origins for browser requests. Other preview or staging origins require explicit approval and configuration. CORS is not a replacement for authentication or authorisation.

## Running Tests

From `ALCore`, using its Python environment:

```powershell
python -m pytest -q
```

For verbose output, use `python -m pytest -v`. Without activation:

```powershell
.\.venv\Scripts\python.exe -m pytest -q
```

Run blockchain contract tests separately from `ALCore/blockchain`:

```powershell
npx hardhat test
```

The automated backend suite covers authentication, role permissions, application ownership, AI integration and persistence, tokenization, audit verification, lifecycle transitions, messaging, feedback CORS and appraisal payments. Mocked tests should be supplemented by live synthetic integration checks:

- Register/sign in and confirm role-based permissions.
- Pay the sandbox appraisal fee and verify that unpaid applications cannot be assessed. Complete an application from assessment through simulated closure.
- Confirm tokenization and audit verification on the intended chain.
- Restart the persistent node and confirm the same transaction remains verifiable.
- Exchange messages between AL-Mobile and AL-Web.
- Verify standalone valuation, support and review operations.
- Verify allowed and denied browser origins.

Run the full regression suite before committing changes. Keep local secrets, generated Ignition deployment records and personal startup scripts out of shared commits.

## Development API and Deployment

AL-Core Cloud Run endpoint (London, `europe-west2`):

- API: https://agentic-lender-525895646792.europe-west2.run.app
- Swagger: https://agentic-lender-525895646792.europe-west2.run.app/docs
- Health: https://agentic-lender-525895646792.europe-west2.run.app/health

The Dockerfile is located at `ALCore/Dockerfile`. The existing deployment uses Google Cloud Build and the Cloud Run service's Google Cloud identity for Firebase access. Verify the active deployment trigger, service identity, revision and API reachability before relying on the deployed service.

## Further Documentation

- [API integration guide](API_INTEGRATION.md)
- [Standalone property valuation API](docs/PROPERTY_VALUATION_API.md)
- [Application lifecycle](docs/APPLICATION_LIFECYCLE.md)
- [Blockchain deployment](docs/BLOCKCHAIN_DEPLOYMENT.md)
- [Borrower feedback API](docs/BORROWER_FEEDBACK_API.md)
- [Collateral assessment](docs/COLLATERAL_ASSESSMENT.md)
- [Portfolio stress testing](docs/PORTFOLIO_STRESS_TESTING.md)
- [Staff account provisioning](docs/STAFF_ACCOUNT_PROVISIONING.md)
- [Staff invitations](docs/STAFF_INVITATIONS.md)
- [Messaging API](docs/MESSAGING_API.md)
- [Appraisal payment API](docs/APPRAISAL_PAYMENT_API.md)
