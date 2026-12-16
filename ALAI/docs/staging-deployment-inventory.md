# ALAI Staging Deployment Inventory

> **Reusable operational inventory** derived from `ALAI-Staging-Deployment-Agent-Spec.md` (28 November 2026).  
> Use this document to record, audit, and update non-secret cloud infrastructure, GitHub environment variables, pinned ML model releases, CI/CD artifacts, active/rollback Cloud Run revisions, and caller integration evidence across staging rollouts.

> **Security & Handling Rules**
> - **Never** record secret values, API keys (`GROQ_API_KEY`), `.env` contents, tokens, service-account JSON keys, or real borrower PII in this file.
> - Use `MISSING` for unconfirmed or unprovisioned resources, `TBD` for pending values, and `NOT RUN` / `PASS` / `FAIL` / `BLOCKED` for verification states.
> - Do **not** infer deployed hostnames, project IDs, or model hashes from client defaults or examples; record only verified values.
> - Use **synthetic data only** for staging smoke tests and caller acceptance records.

---

## 1. Environment & Metadata

| Field | Value | Notes |
|---|---|---|
| Repository | `mortgee-group/agentic_lender` | Monorepo containing `ALAI/`, `ALCore/`, `ALWeb/`, `ALMobile/` |
| Target Environment | `staging` | GitHub environment restricted to `refs/heads/main` |
| Dedicated Cloud Run Service | `alai-staging` | Must remain distinct from existing staging backend services |
| Last Updated (UTC) | `2026-11-29T23:36:30Z` | Update on each infrastructure, model, or release change |
| Updated By | `Dim4ks-git` | Maintainer handle |
| Current Active Model Tag | `models-v1` | Format: `models-v<N>` (published in `M01`; lock file in `M02`) |
| Current Active Cloud Run Revision | `TBD` | From `D04b` summary |
| Last Known-Good Revision (Rollback) | `TBD` | Keep image digest & secret version retained |
| Stable Service URL | `TBD` | HTTPS origin without trailing slash; **never** use candidate URL |

---

## 2. Cloud & Identity Inventory (G01 / G02)

### 2.1 GCP Project, Registry & Existing Services (G01)

| Resource | Variable / Identifier | Value | Status (`CONFIRMED` / `MISSING`) | Notes |
|---|---|---|---|---|
| GCP Project ID | `ALAI_GCP_PROJECT_ID` | `agentic-lender-8ad70` | `CONFIRMED` | Project number `525895646792` (`ACTIVE`); matches repo variable `GCP_PROJECT_ID` |
| Billing / Credit Account | — | `billingAccounts/01F726-D28B08-FE34F7` (`billingEnabled: true`) | `CONFIRMED` | Project billing linkage confirmed via `gcloud billing projects describe`; account-level credit balance & budget notification require billing-account admin verification |
| GCP Region | `ALAI_GCP_REGION` | `europe-west2` | `CONFIRMED` | Matches deployed Cloud Run service and regional Artifact Registry repository |
| Artifact Registry Repo (Docker) | `ALAI_ARTIFACT_REPOSITORY` | `cloud-run-source-deploy` | `CONFIRMED` | Existing `DOCKER` (`STANDARD_REPOSITORY`) repo at `projects/agentic-lender-8ad70/locations/europe-west2/repositories/cloud-run-source-deploy` reused in `G02` (`roles/artifactregistry.writer` bound to `alai-deploy@...`) |
| Existing Staging Backend #1 (`ALCore`) | — | `agentic-lender` (Cloud Run, `europe-west2`) | `CONFIRMED` | Active revision `agentic-lender-00043-qk8`, runtime SA `al-core-runtime@agentic-lender-8ad70.iam.gserviceaccount.com`, URL `https://agentic-lender-525895646792.europe-west2.run.app` (`https://agentic-lender-5xxfb4sg7q-nw.a.run.app`); `AI_SERVICE_URL` env var not yet configured on service (for `I01`) |
| Existing Staging Backend #2 (`WAHA`) | — | `waha-vm` (Compute Engine VM, `europe-west1-b`) | `CONFIRMED` | `e2-medium` (`RUNNING`, external IP `34.79.104.66`, network `waha-net`). Only 1 Cloud Run service (`agentic-lender`) currently exists in `agentic-lender-8ad70`; `alai-staging` will not collide with or replace either existing backend |
| New Dedicated ALAI Service | `ALAI_CLOUD_RUN_SERVICE` | `alai-staging` | `MISSING` | Confirmed distinct from `agentic-lender` and `waha-vm`; not yet created in Cloud Run (bootstrapped by `D02b` after `G02`) |
| Exact `ALWeb` Staging Origin | `ALAI_WEB_ORIGIN` | `https://agentic-lender-8ad70.web.app` | `CONFIRMED` | Maintainer-selected Firebase Hosting origin for `agentic-lender-8ad70` (`ALAI_WEB_ORIGIN` set in GitHub `staging` environment in `G02`; publish `ALWeb` release before `I02` browser acceptance check) |
| Workload Identity Provider | `ALAI_WORKLOAD_IDENTITY_PROVIDER` | `projects/525895646792/locations/global/workloadIdentityPools/github-dev/providers/github-actions` | `CONFIRMED` | `ACTIVE` OIDC provider (`https://token.actions.githubusercontent.com`); attribute condition enforces `assertion.repository == 'mortgee-group/agentic_lender' && assertion.ref == 'refs/heads/main'` |
| Deploy Service Account | `ALAI_DEPLOY_SERVICE_ACCOUNT` | `alai-deploy@agentic-lender-8ad70.iam.gserviceaccount.com` | `CONFIRMED` | Provisioned and bound in `G02` (`roles/artifactregistry.writer` on `cloud-run-source-deploy`, `roles/run.admin` on project, `roles/iam.serviceAccountUser` on `alai-runtime@...`, `roles/iam.workloadIdentityUser` for `mortgee-group/agentic_lender` via `github-dev` WIF pool) |
| Runtime Service Account | `ALAI_RUNTIME_SERVICE_ACCOUNT` | `alai-runtime@agentic-lender-8ad70.iam.gserviceaccount.com` | `CONFIRMED` | Provisioned and bound in `G02` (distinct from `al-core-runtime@...`; granted `roles/secretmanager.secretAccessor` on `alai-groq-key` only) |

### 2.2 Required GCP APIs (G02)

| API | Purpose | Enabled (`YES` / `NO` / `TBD`) |
|---|---|---|
| `run.googleapis.com` | Cloud Run service deployment and traffic management | `YES` |
| `artifactregistry.googleapis.com` | Docker image storage and digest resolution | `YES` |
| `secretmanager.googleapis.com` | Server-side `GROQ_API_KEY` injection | `YES` |
| `iamcredentials.googleapis.com` | OIDC token exchange / SA impersonation | `YES` |
| `sts.googleapis.com` | Security Token Service for WIF | `YES` |
| `iam.googleapis.com` | Service account & IAM policy administration | `YES` |

### 2.3 IAM Bindings & Secret Manager Metadata (G02 — Non-Secret Only)

| Principal / Resource | Role / Setting | Target Scope | Verified (`YES` / `NO`) |
|---|---|---|---|
| Deploy SA (`ALAI_DEPLOY_SERVICE_ACCOUNT`) | `roles/artifactregistry.writer` | Destination Artifact Registry repo (`cloud-run-source-deploy` in `europe-west2`) | `YES` |
| Deploy SA (`ALAI_DEPLOY_SERVICE_ACCOUNT`) | `roles/run.admin` | Staging project `agentic-lender-8ad70` (scope to `alai-staging` post-bootstrap where supported) | `YES` |
| Deploy SA (`ALAI_DEPLOY_SERVICE_ACCOUNT`) | `roles/iam.serviceAccountUser` | Runtime SA (`alai-runtime@agentic-lender-8ad70.iam.gserviceaccount.com`) | `YES` |
| GitHub OIDC `principalSet` (`mortgee-group/agentic_lender`, `refs/heads/main`) | `roles/iam.workloadIdentityUser` | Deploy SA (`alai-deploy@agentic-lender-8ad70.iam.gserviceaccount.com`) | `YES` |
| Runtime SA (`ALAI_RUNTIME_SERVICE_ACCOUNT`) | `roles/secretmanager.secretAccessor` | Single secret `alai-groq-key` | `YES` |
| Cloud Run Service Agent | Same-project image-puller permissions | Intact on Artifact Registry repo (`service-525895646792@serverless-robot-prod.iam.gserviceaccount.com` holds `roles/run.serviceAgent`) | `YES` |

| Secret / Provider Metadata | Value | Notes |
|---|---|---|
| Secret Manager Secret Name | `alai-groq-key` | Created in `G02` (`projects/525895646792/secrets/alai-groq-key`, automatic replication); mounted as `GROQ_API_KEY` |
| Active Numeric Secret Version (`ALAI_GROQ_SECRET_VERSION`) | `1` | Enabled (`2026-11-29T21:07:42Z`); preserve versions needed by rollback revisions |
| Groq Model | `openai/gpt-oss-120b` | Verified `active: True` via Groq models & chat completions API in `G02` (accessed via `groq/openai/gpt-oss-120b` for all 4 CrewAI agents) |
| Groq Quota & Spend Limits Verified | `YES` | Verified via Groq API rate-limit headers (`x-ratelimit-limit-requests: 1000`, `x-ratelimit-limit-tokens: 8000`); GCP credits do **not** cover Groq usage |
| GCP Budget Notification Configured | `Manual billing-account admin action` | Billing account `01F726-D28B08-FE34F7` is linked (`billingEnabled: true`); configure budget alerts in GCP Billing Console |

### 2.4 GitHub `staging` Environment Variables (G02)

> GitHub environment `staging` (`id: 28950086126`) created and restricted to branch `main` (`custom_branch_policies: true`, branch policy `main` `id: 68781877`) in `G02`. All 9 variables are non-secret configuration values; CI holds **no** SA JSON keys and **no** Groq API key.

| # | GitHub Variable Name | Workflow Env Mapping | Required Format / Constraint | Value | Configured (`YES` / `NO`) |
|---|---|---|---|---|---|
| 1 | `ALAI_GCP_PROJECT_ID` | `PROJECT` | Non-empty GCP project ID | `agentic-lender-8ad70` | `YES` |
| 2 | `ALAI_GCP_REGION` | `REGION` | Non-empty GCP region | `europe-west2` | `YES` |
| 3 | `ALAI_ARTIFACT_REPOSITORY` | `REPO` | Docker-format Artifact Registry repo name | `cloud-run-source-deploy` | `YES` |
| 4 | `ALAI_CLOUD_RUN_SERVICE` | `SERVICE` | Must equal `alai-staging` | `alai-staging` | `YES` |
| 5 | `ALAI_WORKLOAD_IDENTITY_PROVIDER` | — | Full `projects/<NUMBER>/...` provider resource name | `projects/525895646792/locations/global/workloadIdentityPools/github-dev/providers/github-actions` | `YES` |
| 6 | `ALAI_DEPLOY_SERVICE_ACCOUNT` | — | Deploy SA email | `alai-deploy@agentic-lender-8ad70.iam.gserviceaccount.com` | `YES` |
| 7 | `ALAI_RUNTIME_SERVICE_ACCOUNT` | `RUNTIME_SA` | Runtime SA email | `alai-runtime@agentic-lender-8ad70.iam.gserviceaccount.com` | `YES` |
| 8 | `ALAI_GROQ_SECRET_VERSION` | `GROQ_VERSION` | Positive integer (Secret Manager version) | `1` | `YES` |
| 9 | `ALAI_WEB_ORIGIN` | `WEB_ORIGIN` | Exact `https://...` origin (no path, credentials, query, fragment, trailing slash, or wildcard) | `https://agentic-lender-8ad70.web.app` | `YES` |

<details>
<summary>Read-only G01 / G02 verification commands (click to expand)</summary>

```bash
# G01 discovery
gcloud run services list --project="$PROJECT"
gcloud artifacts repositories list --project="$PROJECT"

# G02 metadata verification (never prints secret payloads)
gcloud artifacts repositories describe "$REPO" --location="$REGION" --project="$PROJECT"
gcloud iam service-accounts get-iam-policy "$DEPLOY_SA" --project="$PROJECT"
gcloud secrets get-iam-policy alai-groq-key --project="$PROJECT"
gcloud secrets versions list alai-groq-key --project="$PROJECT"
```
</details>

---

## 3. Runtime, Container & Dependency Baseline (S01 / S02 / P02 / D02b)

### 3.1 Secret Hygiene (S01)

| Check | Expected State | Status (`PASS` / `FAIL` / `NOT RUN`) | Date |
|---|---|---|---|
| `git ls-files -- ALAI/.env` | Empty output (not tracked in Git index) | `PASS` | `2026-11-29` |
| `git check-ignore ALAI/.env` | Succeeds (ignored by `ALAI/.gitignore`) | `PASS` | `2026-11-29` |
| Historic `.env` credential rotation check | Maintainer verified & rotated if previously committed | `NOT RUN` | `TBD (maintainer action)` |

### 3.2 Python & ML Library Pinning (S02)

> Training and serving **must** use matching Python and ML library versions (`python:3.12-slim-bookworm`, `linux/amd64`).

| Component / Package | `ALAI/requirements.txt` Pin | Resolved Version (`S02`) | Notes |
|---|---|---|---|
| Base Image | `python:3.12-slim-bookworm` (`linux/amd64`) | `python:3.12-slim-bookworm` (`linux/amd64`) | Non-root user `10001:10001`, `WORKDIR /opt/alai` |
| Python | `3.12.x` | `3.12.16 (main, Nov 24 2026, 05:00:45) [GCC 12.2.0]` | Full `sys.version` verified in S02 |
| `scikit-learn` | `==1.5.2` | `1.5.2` | Must match local training venv |
| `numpy` | `==1.26.4` | `1.26.4` | Must match local training venv |
| `pandas` | `==2.2.3` | `2.2.3` | Must match local training venv |
| `joblib` | `==1.4.2` | `1.4.2` | Must match local training venv |
| `scipy` | `==1.17.1` | `1.17.1` | Pinned observed SciPy version in `ALAI/requirements.txt` |
| `crewai` | `==1.15.23` | `1.15.23` (`pip check` passed) | Uses `groq/openai/gpt-oss-120b` across all 4 agents |
| `fastapi` | `==0.115.0` | `0.115.0` (`pip check` passed) | Entrypoint: `app.main:app` |
| `uvicorn[standard]` | `>=0.31.1,<1.0` | Verified (`pip check` passed) | Single process, binds `0.0.0.0:${PORT:-8080}` |
| `pydantic` | `==2.12` | `2.12` (`pip check` passed) | Validates `ValuationOutput` & `UnderwritingDecision` |
| `httpx` | `==0.28.1` | `0.28.1` (`pip check` passed) | Kept for ECB helper |
| `pytest` | `==8.3.3` | `8.3.3` (`pip check` passed) | Offline CI selection: `-m "not live_provider"` |

### 3.3 Cloud Run Service Configuration Defaults (D02b)

| Parameter | Default Value | Rationale / Constraint |
|---|---|---|
| Ingress | `--ingress=all` | Public staging contract |
| Invoker IAM | `--no-invoker-iam-check` | Anonymous inference; enable only on `alai-staging` |
| Port | `8080` (`${PORT:-8080}`) | Verified locally on `PORT=9090` (`P02` / `C05`) |
| CPU / Throttling | `--cpu=1`, `--cpu-throttling` | Request-based CPU |
| Memory | `--memory=2Gi` | Initial setting to measure with real KNN/RF models |
| Scaling | `--min=0`, `--max=1`, `--concurrency=1` | Initial staging cost/isolation bounds |
| Request Timeout | `--timeout=240s` | Exceeds 180s crew wait, 200s ALCore timeout, and 235s smoke timeout |
| Container Env Vars | `PYTHONUNBUFFERED=1`, `PYTHONDONTWRITEBYTECODE=1`, `HOME=/tmp`, `OTEL_SDK_DISABLED=true`, `CREWAI_DISABLE_TRACING=true`, `ALWEB_ORIGIN=<ALAI_WEB_ORIGIN>` | `GROQ_API_KEY` mounted from Secret Manager `alai-groq-key:<version>` |

---

## 4. Model Release & Lock Registry (M01 / M02 / M03)

> Models are trained locally, published as immutable pairs (`daft_housing_model_knn.joblib` and `daft_housing_model_rf.joblib`) to versioned GitHub Releases (`^models-v[1-9][0-9]*$`, `--latest=false`), and pinned in `ALAI/model-release.json`. Never overwrite existing release assets; publish a new `models-v<N+1>` release for every update.

### 4.1 Model Release History

| Release Tag | Target Git Commit | KNN SHA-256 & Size (Bytes) | RF SHA-256 & Size (Bytes) | Eval Metrics (KNN / RF MAE & R²) | ML Lib Versions | Status (`ACTIVE` / `SUPERSEDED` / `PLANNED`) | Notes |
|---|---|---|---|---|---|---|---|
| `models-v1` | `e81bc150ed9184019a8efec5c0e9893fe3c1deb8` | `dc0961c3dccaab913513510f0f39c8918eafd7249a049a8b18ea941e6f2dc2c4` (`664482` B) | `1d427f3b056c0c65d77ad6696142a662177fefcbe167d4235c353fc23223888b` (`116583376` B) | KNN: MAE €166,026.51, R² 0.6300 / RF: MAE €150,375.91, R² 0.6916 | Python 3.12.15, sklearn 1.5.2, scipy 1.17.1, pandas 2.2.3, numpy 1.26.4, joblib 1.4.2 | `ACTIVE` | Initial staging baseline ([release](https://github.com/mortgee-group/agentic_lender/releases/tag/models-v1)) |
| *(add new row per release)* | | | | | | | |

### 4.2 Active Lock File Snapshot (`ALAI/model-release.json`)

- Expected schema: exactly 3 string keys — `tag`, `knn_sha256`, `rf_sha256` (64 lowercase hex chars).
- Pinned contents (`M02` verified):
  ```json
  {
    "tag": "models-v1",
    "knn_sha256": "dc0961c3dccaab913513510f0f39c8918eafd7249a049a8b18ea941e6f2dc2c4",
    "rf_sha256": "1d427f3b056c0c65d77ad6696142a662177fefcbe167d4235c353fc23223888b"
  }
  ```
- Local verification command:
  ```bash
  python -m json.tool ALAI/model-release.json
  sha256sum ALAI/ml/model/daft_housing_model_knn.joblib ALAI/ml/model/daft_housing_model_rf.joblib
  ```

---

## 5. Repository Artifacts & CI/CD Inventory (A01–A05 / P01–P03 / C01–C05 / D01–D04c)

### 5.1 Managed Code, Script & Config Files

| Path | Card(s) | Action (`Create` / `Modify`) | Role in Pipeline / Service | Status (`DONE` / `PENDING`) |
|---|---|---|---|---|
| `ALAI/.gitignore` | `S01` | Modify / Create | Exclude `.env`, `.env.*`, `ml/model/*.joblib`, `.venv/` (allow `!.env.example`) | `DONE` |
| `ALAI/requirements.txt` | `S02` | Modify (if needed) | Pin resolved `scipy` (`scipy==1.17.1`) and verify Python 3.12 resolution | `DONE` |
| `ALAI/model-release.json` | `M02` | Create | Pinned `tag`, `knn_sha256`, `rf_sha256` lock file | `DONE` |
| `ALAI/ci/fetch-models.sh` | `M03` | Create | Download & SHA-256 verify pinned models before Python imports | `DONE` |
| `ALAI/ai/crew.py` | `A01`, `A05` | Modify | All 4 agents on `get_cloud_llm_groq()`; remove duplicate `@agent`; `output_pydantic=ValuationOutput` | `DONE` |
| `ALAI/app/main.py` | `A02`, `A03`, `A05` | Modify | Offline `ai_health`, `ALWEB_ORIGIN` CORS middleware, typed/fenced `ValuationOutput` parsing | `DONE` |
| `ALAI/pytest.ini` | `A04` | Modify | Register `live_provider` marker | `DONE` |
| `ALAI/tests/test_llms.py` | `A04` | Modify | Apply `pytestmark = pytest.mark.live_provider` | `DONE` |
| `ALAI/tests/test_crew_smoke.py` | `A04` | Modify | Add `@pytest.mark.live_provider` to live crew test | `DONE` |
| `ALAI/tests/test_ai_endpoints.py` | `A02`, `A05` | Modify | Assert offline health fields; test raw, fenced, typed & invalid valuation outputs | `DONE` |
| `ALAI/tests/test_ml_endpoints.py` | `A02` | Modify | Assert offline health response contract | `DONE` |
| `ALAI/tests/test_cors.py` | `A03` | Create | Verify `OPTIONS /api/v1/ml/predict/rf` for allowed & disallowed origins | `DONE` |
| `ALAI/ci/package-api.sh` | `P01` | Create | Allowlisted `git archive` export + `tarfile` inspection (`api.tar.gz`) | `DONE` |
| `ALAI/Dockerfile` | `P02` | Create | Runtime container (`python:3.12-slim-bookworm`, Uvicorn on `${PORT:-8080}`) | `DONE` |
| `ALAI/ci/smoke-ml.py` | `P03` | Create | Stdlib HTTP smoke check: `/api/v1/health`, KNN, and RF predictions | `DONE` |
| `ALAI/ci/read-staging.sh` | `D02a` | Create | Check `main` tip freshness & record single 100%-traffic previous revision | `DONE` |
| `ALAI/ci/deploy-candidate.sh` | `D02b` | Create | Deploy digest to `alai-staging` with `--tag=candidate` (`--no-traffic` when prior revision exists) | `DONE` |
| `ALAI/ci/smoke-underwrite.py` | `D03` | Create | Single synthetic `POST /api/v1/ai/underwrite` (235s timeout, no retries) | `DONE` |
| `ALAI/ci/promote.sh` | `D04a` | Create | Re-verify `main` tip & image digest; route 100% traffic to candidate revision | `DONE` |
| `ALAI/ci/recover.sh` | `D04c` | Create | Restore verified previous revision / remove failed `candidate` tag on failure | `DONE` |
| `.github/workflows/alai.yml` | `C01`–`C05`, `D01`–`D04c` | Create / Modify | `ALAI staging` workflow (`scan` → `package` → `deploy` on `main`) | `DONE` |
| `ALWeb/AL-Web-React-Dashboard/.env.example` | `I02` | Modify | Add `VITE_ALAI_BASE_URL=` (keep `VITE_API_BASE_URL` for ALCore) | `PENDING` |
| `ALMobile/app/build.gradle.kts` | `I03` | Modify | Expose debug BuildConfig `ALAI_BASE_URL` from Gradle property `alaiBaseUrl` | `PENDING` |
| `ALMobile/app/src/androidTest/java/com/mortgee/al_mobile/AlaiStagingHealthTest.kt` | `I03` | Create | Device acceptance test calling `GET <ALAI_BASE_URL>api/v1/health` (120s timeout) | `PENDING` |

### 5.2 Pinned Workflow Actions & Security Tools

| Action / Tool | Pinned Reference / Version | Used In |
|---|---|---|
| `actions/checkout` | `d23441a48e516b6c34aea4fa41551a30e30af803` | `scan`, `package`, `deploy` (`persist-credentials: false`) |
| `actions/upload-artifact` | `cf430e030ddbb5b0abf93d22962f4752f3646cd9` | `package` (retention: 3 days, `if-no-files-found: error`) |
| `actions/download-artifact` | `37930b1c2abaa49bbe596cd826c3c89aef350131` | `deploy` (by explicit `artifact-ids`, `merge-multiple: true`) |
| `google-github-actions/auth` | `7c6bc770dae815cd3e89ee6cdf493a5fab2cc093` | `deploy` (WIF OIDC auth) |
| `google-github-actions/setup-gcloud` | `aa5489c8933f4cc7a4f7d45035b3b1440c9c10db` | `deploy` (Cloud Run & Artifact Registry CLI) |
| Gitleaks CLI | `8.30.1` (checksum-pinned per `.github/workflows/mobile.yml`) | `scan` (redacted output, scoped to ALAI paths & workflow) |

### 5.3 CI Artifact Naming & Concurrency Contract

- **API Artifact**: `alai-api-${{ github.sha }}-${{ github.run_attempt }}` → job output `needs.package.outputs.api_id`
- **Models Artifact**: `alai-models-${{ github.sha }}-${{ github.run_attempt }}` → job output `needs.package.outputs.models_id`
- **Deploy Concurrency Group**: `alai-staging` (`cancel-in-progress: false`)
- **Registry Image Tag**: `${REGION}-docker.pkg.dev/${PROJECT}/${REPO}/alai:${GITHUB_SHA}-${GITHUB_RUN_ID}-${GITHUB_RUN_ATTEMPT}` (resolved and deployed strictly by immutable `@sha256:<64hex>` digest)

---

## 6. Staging Deployment & Rollback Log (D01–D04c)

> Append a new row for every staging deployment attempt on `main` (and any manual rollback). Never delete the row for the last known-good revision while it remains the rollback target.

| Date (UTC) | Git Commit (`GITHUB_SHA`) | Actions Run ID | Artifact IDs (`api_id` / `models_id`) | Model Tag | Image Digest (`IMAGE_REF`) | Groq Secret Ver. | Candidate Revision | Previous Revision | Underwrite Smoke (`status` / elapsed) | Outcome (`PROMOTED` / `SUPERSEDED` / `ROLLED BACK` / `FAILED`) | Stable Service URL |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `TBD` | `TBD` | `TBD` | `TBD` / `TBD` | `models-v1` | `TBD` | `TBD` | `TBD` | *(none — bootstrap)* | `TBD` | `NOT RUN` | `TBD` |

### Manual Rollback Procedure (D04c)

1. Confirm the target `<PREVIOUS_REVISION>` from the log above and verify its image digest and `alai-groq-key` secret version are still retained.
2. Route 100% traffic back to the known-good revision:
   ```bash
   gcloud run services update-traffic alai-staging \
     --project="$PROJECT" \
     --region="$REGION" \
     --to-revisions="$PREVIOUS_REVISION=100" \
     --quiet
   ```
3. Re-verify traffic and run health/ML smoke checks against the stable URL:
   ```bash
   gcloud run services describe alai-staging --project="$PROJECT" --region="$REGION" --format=json | \
     jq -er '[.status.traffic[] | select((.percent // 0)>0)]'
   python ALAI/ci/smoke-ml.py "$SERVICE_URL"
   ```
4. If a **first bootstrap** fails with no prior revision, withhold caller handoff, re-enable the Cloud Run Invoker IAM check on `alai-staging`, and verify anonymous requests are rejected until fixed.

---

## 7. Caller Integration Inventory (I01–I03)

> All caller configurations must point to the **stable** `D04b` Cloud Run URL — never a `candidate` tag URL. Keep `ALCore` authentication tokens strictly on `ALCore` clients.

| Caller | Card | Config Variable / Property | Target URL Format | Owner | Verification Evidence (Synthetic Only) | Status (`PASS` / `FAIL` / `NOT RUN`) |
|---|---|---|---|---|---|---|
| **ALCore** (Backend) | `I01` | `AI_SERVICE_URL` (Cloud Run env var on staging Core service `agentic-lender` in `europe-west2`) | `https://<host>.run.app` (no trailing slash, no `/api`) | `Agent / Dim4ks-git` | Verified `ALCore/app/ai_client.py` (`timeout=30.0` assess, `timeout=200.0` underwrite > 180s crew wait), `ALCore/app/main.py::underwrite_mortgage_application` (`UNDERWRITER` role, `APPLIED` status, `has_valuation`, persists `AI_DELIBERATED`), and `cloudbuild.yaml` (trigger `058d1c3c-9713-43ca-89aa-15026b8c44be` omits `--set-env-vars`/`--clear-env-vars`, preserving `--update-env-vars`). Live Cloud Run update, `ALCore/tests/test_ai_underwriting.py` (requires local ADC for `app/firebase.py`), and synthetic `APPLIED` → `AI_DELIBERATED` run pending `D04b` stable `alai-staging` URL (`TBD`) | `NOT RUN` |
| **ALWeb** (React Dashboard) | `I02` | `VITE_ALAI_BASE_URL` (in `.env.example` & staging build env; keep `VITE_API_BASE_URL` for Core) | `https://<host>.run.app` | `TBD` | Browser devtools on exact deployed `ALAI_WEB_ORIGIN`: `OPTIONS` preflight allows origin + `POST /api/v1/ml/predict/rf` HTTP 200 readable in JS | `NOT RUN` |
| **ALMobile** (Android) | `I03` | Gradle `-PalaiBaseUrl` → debug BuildConfig `ALAI_BASE_URL` (keep `apiBaseUrl` for Core) | `https://<host>.run.app/` (**with** trailing slash) | `TBD` | `sh ./gradlew :app:connectedDebugAndroidTest -PalaiBaseUrl="$ALAI_URL/" -Pandroid.testInstrumentationRunnerArguments.class=com.mortgee.al_mobile.AlaiStagingHealthTest` (actual PASS, not skip) | `NOT RUN` |

---

## 8. Card Dispatch & Progress Tracker

| Phase | Card | Summary | Dependencies | Owner | Status (`NOT RUN` / `IN PROGRESS` / `PASS` / `FAIL` / `BLOCKED`) | Evidence / PR / Run Link |
|---|---|---|---|---|---|---|
| Foundation | `S01` | Untrack/ignore `ALAI/.env` & model/venv files | None | `Agent` | `PASS` | `ALAI/.gitignore` updated; `ALAI/.env` untracked (`git ls-files` empty, `git check-ignore` passes) |
| Foundation | `S02` | Verify Python 3.12 deps & pin `scipy` | None | `Agent` | `PASS` | `scipy==1.17.1` pinned in `ALAI/requirements.txt`; verified on `python:3.12-slim-bookworm` (`3.12.16`, `scipy 1.17.1`, `sklearn 1.5.2`, `pandas 2.2.3`, `numpy 1.26.4`, `joblib 1.4.2`, `pip check` clean) |
| Models | `M01` | Train locally & publish `models-v1` GitHub Release | `S02` | `Agent / Dim4ks-git` | `PASS` | Published [`models-v1`](https://github.com/mortgee-group/agentic_lender/releases/tag/models-v1) (`--latest=false`, target `e81bc150ed9184019a8efec5c0e9893fe3c1deb8`); 13 ML & valuation tests passed; KNN/RF SHA-256 & sizes verified |
| Models | `M02` | Pin tag & SHA-256 hashes in `ALAI/model-release.json` | `M01` | `Agent` | `PASS` | `ALAI/model-release.json` created with `models-v1` and verified local KNN/RF SHA-256 hashes (`python -m json.tool` & `sha256sum` match) |
| Models | `M03` | Add `ALAI/ci/fetch-models.sh` with SHA-256 verification | `M02` | `Agent` | `PASS` | `ALAI/ci/fetch-models.sh` created & verified against `models-v1` release; tampered `rf_sha256` fails nonzero and leaves `DEST` absent |
| Serving | `A01` | Route all 4 crew agents to Groq; fix duplicate `@agent` | `S02`, `M03` (for tests) | `Agent` | `PASS` | `ALAI/ai/crew.py` updated: all 4 agents call `get_cloud_llm_groq()`, unused `get_local_llm` import & duplicate `@agent` removed; `py_compile` & AST check passed |
| Serving | `A02` | Fast offline `ai_health` without localhost Ollama probe | `S02`, `M03` (for tests) | `Agent` | `PASS` | `ALAI/app/main.py` updated to return `{"status":"ok","groq_key_set":bool(os.getenv("GROQ_API_KEY")),"ollama_reachable":False}`; health tests in `test_ai_endpoints.py` & `test_ml_endpoints.py` passed (`2 passed`) |
| Serving | `A03` | Configure `ALWEB_ORIGIN` CORS middleware & `test_cors.py` | `S02`, `M03` (for tests) | `Agent` | `PASS` | `ALAI/app/main.py` configures `CORSMiddleware` when `ALWEB_ORIGIN` is nonempty; `ALAI/tests/test_cors.py` passed (`2 passed`) |
| Serving | `A04` | Register `live_provider` marker for deterministic CI pytest | None | `Agent` | `PASS` | `live_provider` marker registered in `ALAI/pytest.ini` and applied to `test_llms.py` & `test_crew_smoke.py` (`23 passed, 3 deselected` with `-m "not live_provider"`). |
| Serving | `A05` | Typed/fenced `ValuationOutput` parsing & tests | `A01`, `M03` (for tests) | `Agent` | `PASS` | `python -m pytest -q tests/test_ai_endpoints.py` (8 passed). Typed output takes precedence over raw text. Plain and fenced JSON produce the expected valuation. Invalid text and mismatched fences return HTTP 422. Local model hashes matched `models-v1`. |
| Packaging | `P01` | Allowlisted `ALAI/ci/package-api.sh` | `P02` (for final check) | `Agent` | `PASS` | `ALAI/ci/package-api.sh` created (`bash -n` clean). Verified in isolated Git commit with `ALAI/Dockerfile` (`tar -tzf` lists only allowlisted `app/`, `ai/`, `config.py`, `requirements.txt`, `Dockerfile`, `model-release.json`; rejects existing output path and dummy `ai/.env`). Final live branch export check passed with committed `ALAI/Dockerfile` (`P02`). |
| Packaging | `P02` | Runtime `ALAI/Dockerfile` (`${PORT:-8080}`) | None (models to boot) | `Agent` | `PASS` | `ALAI/Dockerfile` created (`python:3.12-slim-bookworm`, `USER 10001:10001`, `WORKDIR /opt/alai`, single Uvicorn process on `${PORT:-8080}`); assembled context built as `alai-port-test` with `models-v1` KNN/RF artifacts (`pip check` clean) and verified with `PORT=9090` (`GET http://127.0.0.1:9090/api/v1/health` → `HTTP/1.1 200 OK`, `{"status":"ok","groq_key_set":false,"ollama_reachable":false}`). |
| Packaging | `P03` | Stdlib `ALAI/ci/smoke-ml.py` | None (running API to run) | `Agent` | `PASS` | `ALAI/ci/smoke-ml.py` created (`python -m py_compile` clean); verified against running `alai-port-test` container on `http://127.0.0.1:9090` (`health: PASS (status=ok)`, `knn: PASS (model=knn prediction=665584.83)`, `rf: PASS (model=rf prediction=509479.25)`). |
| Cloud Setup | `G01` | Read-only GCP & caller inventory | None | `Agent / Dim4ks-git` | `PASS` | Read-only GCP & GitHub discovery completed: project `agentic-lender-8ad70` (`525895646792`, billing `billingAccounts/01F726-D28B08-FE34F7` enabled), region `europe-west2`, Docker repo `cloud-run-source-deploy`, existing backends `agentic-lender` (Cloud Run `ALCore`) & `waha-vm` (GCE `europe-west1-b`) confirmed distinct from `alai-staging`, WIF provider `projects/525895646792/locations/global/workloadIdentityPools/github-dev/providers/github-actions` confirmed; marked `ALAI_DEPLOY_SERVICE_ACCOUNT`, `ALAI_RUNTIME_SERVICE_ACCOUNT`, `ALAI_WEB_ORIGIN`, `secretmanager.googleapis.com` / `alai-groq-key`, and GitHub `staging` environment (`9` `ALAI_*` vars) as `MISSING` for `G02`. |
| Cloud Setup | `G02` | GCP APIs, IAM/WIF, Secret Manager, 9 GitHub vars | `G01` | `Agent / Dim4ks-git` | `PASS` | Enabled all 6 GCP APIs (including `secretmanager.googleapis.com`); created `alai-deploy@agentic-lender-8ad70.iam.gserviceaccount.com` & `alai-runtime@agentic-lender-8ad70.iam.gserviceaccount.com`; bound `roles/artifactregistry.writer` on `cloud-run-source-deploy`, `roles/run.admin` on project, `roles/iam.serviceAccountUser` on runtime SA, and `roles/iam.workloadIdentityUser` for `mortgee-group/agentic_lender` (`refs/heads/main`); created `alai-groq-key` version `1` and bound `roles/secretmanager.secretAccessor` to runtime SA; verified Groq `openai/gpt-oss-120b` active & quota; created GitHub `staging` environment restricted to `main` with all 9 `ALAI_*` variables configured. |
| CI/CD | `C01` | Workflow trigger + checksum-pinned Gitleaks `scan` job | `S01` | `Agent` | `PASS` | `.github/workflows/alai.yml` installed at monorepo root (`actionlint 1.7.7` clean; `gitleaks 8.30.1` `git` across ALAI commits and `dir` on `ALAI` + `.github/workflows/alai.yml` pass with 0 leaks). |
| CI/CD | `C02` | `package` job: archive, fetch models, Docker build, offline pytest | `C01`, `S02`, `M03`, `A01`–`A05`, `P01`, `P02` | `Agent` | `PASS` | Added `package` job to `.github/workflows/alai.yml` (`ubuntu-24.04`, `needs: scan`, `timeout-minutes: 45`, `contents: read`, `actions/checkout@d23441a48e516b6c34aea4fa41551a30e30af803` with `persist-credentials: false`, `GH_TOKEN: ${{ github.token }}` on model fetch step only). Verified with `actionlint 1.7.7` (exit 0) and local end-to-end execution of `package-api.sh`, `fetch-models.sh` (`models-v1`), `docker build --platform linux/amd64`, and `docker run --rm --network none ... pytest -p no:cacheprovider -q -m "not live_provider" tests` (`23 passed, 3 deselected`). |
| CI/CD | `C03` | Upload separate API & models artifacts (`api_id`, `models_id`) | `C02` | `Agent` | `PASS` | Added `package.outputs` (`api_id`, `models_id`), pre-upload verification requiring exactly the two nonempty `.joblib` model files, and two `actions/upload-artifact@cf430e030ddbb5b0abf93d22962f4752f3646cd9` steps (`id: api` for `alai-api-${{ github.sha }}-${{ github.run_attempt }}` and `id: models` for `alai-models-${{ github.sha }}-${{ github.run_attempt }}`, `if-no-files-found: error`, `retention-days: 3`). Verified with `actionlint 1.7.7` (exit 0) and live GitHub Actions run [`46318139345`](https://github.com/mortgee-group/agentic_lender/actions/runs/46318139345) on `deployment/SCRUM-161` (`[15332581843, "alai-api-e745d3839613bda261a39f6ea8b38498a07c7fca-1", 10543]` and `[15332991174, "alai-models-e745d3839613bda261a39f6ea8b38498a07c7fca-1", 20245886]`). |
| CI/CD | `C04` | `deploy` job: `main`-only download by ID & hash verification | `C03`, `G02` | `Agent` | `PASS` | Added `deploy` job to `.github/workflows/alai.yml` (`needs: package`, `if: github.event_name == 'push' && github.ref == 'refs/heads/main'`, `runs-on: ubuntu-24.04`, `timeout-minutes: 45`, `environment: staging`, `permissions: {contents: read, id-token: write}`, concurrency `alai-staging` with `cancel-in-progress: false`, `actions/checkout@d23441a48e516b6c34aea4fa41551a30e30af803` with `persist-credentials: false`, two `actions/download-artifact@37930b1c2abaa49bbe596cd826c3c89aef350131` steps using `needs.package.outputs.api_id` and `needs.package.outputs.models_id` with `merge-multiple: true`, extraction to `$RUNNER_TEMP/context`, `cmp` against `ALAI/model-release.json`, and SHA-256 verification of both `.joblib` files). Verified with `actionlint 1.7.7` (exit 0) and local assembly/tamper verification. |
| CI/CD | `C05` | Local port-9090 smoke check before registry push | `C04`, `P03` | `Agent` | `PASS` | Added single `docker build --platform linux/amd64 --label "org.opencontainers.image.revision=$GITHUB_SHA" -t "alai-delivery:$GITHUB_SHA" "$RUNNER_TEMP/context"` and local `PORT=9090` smoke test step (`docker run -d -p 127.0.0.1:9090:9090 -e PORT=9090 "alai-delivery:$GITHUB_SHA"` with `EXIT` cleanup trap + `python ALAI/ci/smoke-ml.py http://127.0.0.1:9090`) to the `deploy` job in `.github/workflows/alai.yml` prior to any GCP authentication. Verified with `actionlint 1.7.7` (exit 0) and local assembled-context container smoke test (`health: PASS (status=ok)`, `knn: PASS (model=knn prediction=665584.83)`, `rf: PASS (model=rf prediction=509479.25)`). |
| Delivery | `D01` | Push tested image & export immutable digest (`IMAGE_REF`) | `C05`, `G02` | `Agent` | `PASS` | Mapped 7 `ALAI_*` variables to `deploy.env` in `.github/workflows/alai.yml`; added validation for non-empty vars, `SERVICE == alai-staging`, numeric `GROQ_VERSION`, and strict HTTPS `WEB_ORIGIN`; added `google-github-actions/auth@7c6bc770dae815cd3e89ee6cdf493a5fab2cc093`, `google-github-actions/setup-gcloud@aa5489c8933f4cc7a4f7d45035b3b1440c9c10db`, Docker tag/push of `alai-delivery:$GITHUB_SHA`, and immutable digest resolution (`^sha256:[0-9a-f]{64}$`) exported as `IMAGE_REF`. Verified with `actionlint 1.7.7` (exit 0); live push and digest comparison with deployed revision execute on `main` merge (`D04a`). |
| Delivery | `D02a` | `read-staging.sh`: verify `main` tip & capture previous revision | `D01` | `Agent` | `PASS` | `ALAI/ci/read-staging.sh` created (`bash -n` clean) and wired as step `id: state` (`GH_TOKEN: ${{ github.token }}`) in `deploy` job of `.github/workflows/alai.yml` (`actionlint 1.7.7` exit 0); verified stale-tip (`current=false`), bootstrap (`current=true`, `previous=""`), single 100%-traffic revision, and split 90/10 traffic abort. |
| Delivery | `D02b` | `deploy-candidate.sh`: deploy candidate revision & tag URL | `D02a` | `Agent` | `PASS` | `ALAI/ci/deploy-candidate.sh` created (`bash -n` clean) and wired as step `id: candidate` (`if: steps.state.outputs.current == 'true'`, `PREVIOUS: ${{ steps.state.outputs.previous }}`) in `deploy` job of `.github/workflows/alai.yml` (`actionlint 1.7.7` exit 0); verified bootstrap (`PREVIOUS=""`), existing revision (`--no-traffic`), `Ready=False` rejection, and distinct HTTPS `candidate_url` vs `service_url` outputs. |
| Delivery | `D03` | `smoke-underwrite.py`: live ML + single synthetic Groq underwrite | `D02b` | `Agent` | `PASS` | `ALAI/ci/smoke-underwrite.py` created (`python -m py_compile` clean) and wired after `smoke-ml.py` in `deploy` job of `.github/workflows/alai.yml` gated on `steps.state.outputs.current == 'true'` (`actionlint 1.7.7` exit 0); verified single-POST `STAGING-SYNTHETIC` request, 235s timeout, no-redirect/no-retry behavior, structured response validation, and concise status/elapsed/pass-fail output. |
| Delivery | `D04a` | `promote.sh`: re-check tip/digest & shift 100% traffic | `D03` | `Agent` | `PASS` | `ALAI/ci/promote.sh` created (`bash -n` clean) and wired as step `id: promote` (`if: steps.state.outputs.current == 'true'`, `GH_TOKEN: ${{ github.token }}`, `REVISION: ${{ steps.candidate.outputs.revision }}`) after D03 candidate smoke checks in `deploy` job of `.github/workflows/alai.yml` (`actionlint 1.7.7` exit 0); verified superseded-tip early exit (`promoted=false`, summary note, no traffic mutation), candidate tag & image digest match (`promoted=true`, `update-traffic --to-revisions="$REVISION=100"`), and rejection of tag/digest mismatches. |
| Delivery | `D04b` | Verify stable route & publish URL/summary | `D04a` | `Agent` | `PASS` | Added step `id: stable` (`if: steps.promote.outputs.promoted == 'true'`) to `deploy` job of `.github/workflows/alai.yml` (`actionlint 1.7.7` exit 0); verifies `gcloud run services describe` active traffic (`[.status.traffic[] | select((.percent // 0)>0)]`) has exactly one entry matching `REVISION` at `100%`, runs `python ALAI/ci/smoke-ml.py "$SERVICE_URL"` against the stable URL, and appends stable `SERVICE_URL`, `REVISION`, `PREVIOUS`, `IMAGE_REF`, `GITHUB_SHA`, `api_id`, `models_id`, and model tag from `$RUNNER_TEMP/context/model-release.json` to `GITHUB_STEP_SUMMARY`. |
| Delivery | `D04c` | `recover.sh`: safe failure recovery & rollback rehearsal | `D02a`–`D04b` | `Agent` | `PASS` | `ALAI/ci/recover.sh` created (`bash -n` clean) and wired as step `id: recover` (`if: failure() && steps.state.outputs.current == 'true'`, `PREVIOUS`, `REVISION`, `EXPECTED_IMAGE: ${{ env.IMAGE_REF }}`) in `deploy` job of `.github/workflows/alai.yml` (`actionlint 1.7.7` exit 0); verified on synthetic service-state fixtures (`previous=100` leaves traffic untouched & removes `candidate` tag, `candidate=100` restores `PREVIOUS=100`, re-reads/verifies & removes `candidate` tag, `unknown split` 90/10 reports split & aborts without mutation, `first deploy` reports failed bootstrap & Invoker IAM instruction, lost `REVISION` output resolves via `candidate` tag + `imageDigest == EXPECTED_IMAGE`, and digest mismatch aborts before mutation). Live staging rollback rehearsal pending two retained revisions on `main`. |
| Callers | `I01` | Point staging `ALCore` (`AI_SERVICE_URL`) to `alai-staging` | `D04b`, `G01` | `Agent / Dim4ks-git` | `BLOCKED` | Verified `ALCore/app/ai_client.py`, `ALCore/app/main.py::underwrite_mortgage_application`, staging service `agentic-lender` (`europe-west2`, rev `agentic-lender-00043-qk8`), and `cloudbuild.yaml` env-var preservation. Blocked on: (1) `D04b` live deployment on `main` to produce stable `alai-staging` `SERVICE_URL` (`alai-staging` not yet created in Cloud Run), (2) local ADC (`gcloud auth application-default login`) required by `ALCore/app/firebase.py` during `ALCore/tests/test_ai_underwriting.py` collection, and (3) staging underwriter auth + synthetic `APPLIED` application with valuation for live end-to-end persistence verification. |
| Callers | `I02` | Verify browser CORS + RF prediction from `ALWeb` staging origin | `D04b`, `G02` | `TBD` | `NOT RUN` | `TBD` |
| Callers | `I03` | Run Android `AlaiStagingHealthTest` against `alai-staging` | `D04b` | `TBD` | `NOT RUN` | `TBD` |

---

## 9. Acceptance & Recovery Sign-Off Record

| Requirement | Required Evidence (Keep in PR / Deployment Summary) | Status (`PASS` / `FAIL` / `NOT RUN`) | Evidence Reference |
|---|---|---|---|
| Push produces two downloadable artifacts | `C02`–`C03`: link working-branch run showing both artifact IDs and skipped `deploy` job | `NOT RUN` | `TBD` |
| Local models can be upgraded independently | `M01`–`M03`: hash mismatch fails; v2 upgrade updates tag & hashes via PR after tests | `NOT RUN` | `TBD` |
| `main` deploys exact selected API and models | `C04`–`D04b`: merged commit, GitHub artifact IDs, approved tag, image digest, serving revision | `NOT RUN` | `TBD` |
| Container serves on Google's dynamic `$PORT` | `P02`–`P03`, `C05`: local `PORT=9090` check passes; public HTTPS works without port suffix | `NOT RUN` | `TBD` |
| Groq supplies complete underwriting crew | `A01`, `A05`, deterministic endpoint test, and one passing `D03` structured result | `NOT RUN` | `TBD` |
| All three callers have verified access | `I01` Core persisted synthetic result, `I02` browser preflight + POST, `I03` Android device test (not laptop `curl`) | `NOT RUN` | `TBD` |
| Failure cannot silently ship wrong model or broken revision | `M03`/`C04` checksum failure, `D03` provider failure, `D04b`/`D04c` confirmation & rollback rehearsal | `NOT RUN` | `TBD` |
| Staging stays within intended scope | No prod/release job, no Kubernetes, no hosted training; retain active + last-good digests; short (3-day) Actions retention | `NOT RUN` | `TBD` |
