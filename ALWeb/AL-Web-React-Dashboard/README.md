# Agentic Lender — AL-Web

React 19, TypeScript and Vite browser portal for borrowers, mortgage brokers and bank underwriters. AL-Web is the web client in the Agentic Lender third-year group project.

**Development prototype.** Use fictional accounts and mortgage applications only. AI results and stress scenarios are advisory; funding and closure are simulated. No real money is transferred.

## Features

| Workspace | Functions |
|---|---|
| Borrower | Email/password registration and login, mortgage application submission, own application dashboard and status |
| Broker | Assigned-client dashboard, searchable loan pipeline, collateral dossier, property assessment and conversations with assigned borrowers |
| Underwriter | Portfolio dashboard and pipeline, collateral dossier, saved AI Audit Console, human approval/rejection, single-loan and ML-backed portfolio stress scenarios, tokenization recovery and audit verification, simulated funding/closure, PDF/CSV reports and borrower messaging |
| All roles | Firebase-authenticated API connection diagnostics and read-only application access according to AL-Core permissions |

The saved collateral dossier displays ML valuation, asking-price comparison, indicative ML-based LTV, DTI and saved affordability metrics where available. The AI Audit Console displays persisted underwriting findings, agent outputs, deliberation and credit memorandum, without rerunning inference. Older applications may have incomplete evidence; missing evidence is shown explicitly.

The optional single-mortgage stress calculator uses editable assumptions and performs local arithmetic, not ML inference. The portfolio mode calls AL-Core and AL-AI's RF-backed stress endpoint and excludes funded/closed applications. Neither mode changes loan records.

## Architecture

```text
AL-Web (React/TypeScript)           AL-Mobile (Android/Kotlin)
            |                               |
            +--------- Firebase Auth -------+
            |  Firebase ID token in HTTPS API requests
            v
AL-Core (Python/FastAPI) ---- Cloud Firestore
          |             |
          v             v
 AL-AI (RF + agents)   EVM LoanNote contract (persistent Anvil)
```

AL-Web uses the Firebase SDK for authentication and AL-Core's authenticated REST API for profiles, applications, AI, messaging, settlement and reports. The browser does not directly write Firestore or invoke smart contracts. AL-Core enforces roles, record ownership/assignment and lifecycle transitions. Client-side navigation is not a security boundary.

## Prerequisites

- Git and Node.js 24.12.0+ (or Node 26) with npm.
- Access to the shared **development** Firebase Web SDK configuration; Email/Password sign-in enabled.
- An accessible and matching AL-Core deployment or local instance. Full mortgage processing also requires AL-AI's trained model, configured LLM providers and Ollama, plus the designated blockchain environment.
- Fictional borrower, broker and underwriter accounts with valid backend profiles.

## Build and run

From the repository root, after checking your working tree and updating to the intended submission commit:

```bash
cd ALWeb/AL-Web-React-Dashboard
node --version
npm ci
```

Create the local environment file before starting Vite, if it does not already exist.

Windows PowerShell:

```powershell
if (!(Test-Path .env.local)) { Copy-Item .env.example .env.local }
```

Linux/macOS:

```bash
[ -f .env.local ] || cp .env.example .env.local
```

If `.env.local` already exists, keep your current config and compare it with the example rather than overwriting it. Edit `.env.local` and enter the exact Firebase Web app configuration from the project administrator.

| Variable | Value / purpose |
|---|---|
| VITE_FIREBASE_API_KEY | Firebase Web API key |
| VITE_FIREBASE_AUTH_DOMAIN | Firebase Auth domain |
| VITE_FIREBASE_PROJECT_ID | Shared Firebase project ID |
| VITE_FIREBASE_STORAGE_BUCKET | Firebase storage bucket, if configured |
| VITE_FIREBASE_MESSAGING_SENDER_ID | Firebase Web sender ID, if configured |
| VITE_FIREBASE_APP_ID | Firebase Web application ID |
| VITE_API_BASE_URL | Authorised development AL-Core URL; use http://127.0.0.1:8000 for local Core |

The example points to the team's documented Cloud Run development URL. Confirm it runs the required backend revision before testing. VITE variables are browser-visible configuration, not private server credentials. Never place service account keys, LLM provider keys, blockchain signing keys or Firebase ID tokens in VITE variables or commits. Restart Vite after changing the environment.

```bash
npm run build
npm run dev
```

Open http://localhost:5173. The build performs TypeScript checking and produces `dist/`. The legacy Node demo server and `npm run dev:all` are not needed. To preview the build, stop the dev server and run:

```bash
npm run preview -- --host localhost --port 5173
```

AL-Core's CORS configuration must permit the exact frontend origin; the default local development API configuration permits localhost and 127.0.0.1 on port 5173. Deploy `dist/` to an approved host only after configuring the frontend origin and Firebase authorised domains as appropriate; a build does not deploy the site.

### Local full-stack dependencies

Follow the respective subsystem guides:

- [AL-Core setup and API](../../ALCore/README.md)
- [AL-AI setup](../../ALAI/README.md)
- [Persistent blockchain deployment](../../ALCore/docs/BLOCKCHAIN_DEPLOYMENT.md)

For a local stack use different ports for AL-Core (e.g. 8000) and AL-AI (e.g. 5000); set AL-Core's `AI_SERVICE_URL` to the actual AL-AI base URL (default http://localhost:5000, without the API path). Run AL-AI with its trained RF model and required LLM services. AL-Core must use the designated blockchain RPC/contract and matching Firestore data; independently deployed Anvil instances do not share previous tokens or audit history.

## Access and staff provisioning

Registration supports borrowers, brokers and underwriters. Firebase creates the identity and AL-Core creates the Firestore profile with the verified UID/email. Staff registration requires a server-validated invitation; borrowers do not need a code. Existing profiles cannot be overwritten.

See [staff invitations](../../ALCore/docs/STAFF_INVITATIONS.md). Obtain the appropriate invitation from the project administrator; AL-Web does not embed or store invitation codes. If a Firebase identity was created but the profile request failed, use **Complete signup** with the same email/password, intended role and (for staff) correct invitation. Fixed demonstration codes are for synthetic data only and are not production security. Missing or invalid profiles do not grant portal access. No legacy demo-role mapping or localStorage fallback is used.

Use the **API connection status** sidebar link to check AL-Core health, token acceptance, profile identity and permitted role. Never share passwords or ID tokens. The deployed Firestore rules and project IAM must disallow untrusted writes to user roles.

## Demonstration workflow

1. **Borrower:** Register or sign in, submit a fictional mortgage with property and financial inputs, record the application ID.
2. **Assigned broker:** Sign in, open Assigned Pipeline, view the new application, confirm the Android appraisal payment is verified, and run property assessment. Open its Collateral dossier; confirm the saved ML valuation and affordability details persist.
3. **Underwriter:** Open the same record, run AI underwriting, review the saved credit memo and dedicated AI Audit Console, then approve or reject. Approval requires explicit human review and confirmation of the fixed development product rate. A rejection closes the application; it does not mint or fund a loan.
4. **Approved path:** Approval triggers automatic tokenization in AL-Core. Open the settlement panel and refresh, check token ID, transaction hash and audit verification. A pending mint may be recovered via the existing backend endpoint; do not blindly repeat it. Funding is enabled only on a completed, matching verified tokenization. Confirm simulated funding, then close the funded mortgage.
5. **Reports:** In Settlement & Export, select this application, download the individual PDF/CSV audit packs and portfolio CSV. Reports are read-only and the PDF itself is not digitally signed.
6. **Portfolio scenario:** While suitable active applications exist, open Stress Testing > Entire active portfolio, compare zero shock against +100/+200/+300 bps or a property downturn and verify exclusions. Single mortgage mode is a separate local illustrative calculator.
7. **Messages:** Test a borrower-to-assigned-broker conversation and a borrower-to-deciding-underwriter conversation using Android and Web. Staff can open Messages or the borrower messaging panel in a live loan file.

For the full checklist, expected results and evidence placeholders, see [final acceptance tests](docs/FINAL_ACCEPTANCE_TESTS.md).

## Automated checks

From the AL-Web dashboard folder:

```bash
node --experimental-strip-types --test "tests/*.test.mjs"
npm run build
```

The six focused suites cover profile validation, audit evidence matching, portfolio summary calculations, PDF/CSV output, settlement validation and messaging logic. These tests use synthetic data and do not prove live Firebase, AI or blockchain integration. The production build and live acceptance tests are separate requirements. Record actual outputs for the submission; see the acceptance guide.

## Troubleshooting

| Symptom | Check |
|---|---|
| Firebase cannot initialise/sign in | Confirm Web SDK config and Email/Password authentication, correct project and permitted domain |
| 401 | Sign in again; confirm the Firebase project matches AL-Core |
| 403 | Confirm trusted role, broker assignment or conversation eligibility; do not bypass the permission check |
| 404 on profile or evidence | Missing profile uses Complete signup with the intended role and staff invitation if needed; missing saved assessment/evidence remains unavailable |
| 409 | Lifecycle prerequisite or concurrent operation; refresh the application before another action |
| 502/503 during AI or settlement | Verify AL-Core connectivity to AL-AI, model/LLM configuration or blockchain service, as applicable |
| Blockchain UNAVAILABLE/MISMATCH/PENDING | Check the designated chain, contract, saved evidence and backend logs with the AL-Core owner; historical tokens on other instances may not verify. Do not overwrite or re-mint uncertain historical records |
| Browser CORS failure | Check the exact frontend origin and deployed backend CORS configuration |

## Feature and integration documentation

- [Saved collateral dossier](../../ALCore/docs/COLLATERAL_ASSESSMENT.md)
- [AI and Core API integration](../../ALCore/API_INTEGRATION.md)
- [Portfolio stress testing](../../ALCore/docs/PORTFOLIO_STRESS_TESTING.md)
- [Settlement and funding/closure](docs/ON_CHAIN_SETTLEMENT.md)
- [Audit reports](docs/AUDIT_REPORT_EXPORTS.md)
- [Staff messaging](docs/STAFF_MESSAGING.md)
- [Messaging API](../../ALCore/docs/MESSAGING_API.md)

## Known limitations and scope

- Final integrated build, deployment and live acceptance results must be recorded separately. A backend verification result does not mean the Web interface has independently proven blockchain integrity.
- Legacy applications can lack saved AI or collateral evidence, and historical tokenizations on different blockchain instances can fail audit verification. The UI does not fabricate evidence or change historical records to make checks pass.
- The standalone AI preview and single-loan stress example use explicitly labelled fictional/local inputs. Do not use them as evidence of live AI inference.
- Chat uses REST polling and manual refresh, with cursor pagination. Push notifications, read receipts, editing and attachments are not implemented. Ambiguous sends require explicit history review; no automatic resend.
- Audit packs contain sensitive information; the PDF writer transliterates non-ASCII text, while CSV preserves Unicode and is protected against spreadsheet formula injection. Neither file is independently signed.
- The web portal shows server-verified appraisal payment status and gates new broker assessments until payment is verified. Checkout remains in Android; see [appraisal payment status](docs/APPRAISAL_PAYMENT_STATUS.md).

The Stage 1–3 testing guides are historical prototype records only and are not current login, setup or acceptance instructions.
