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
| Last Updated (UTC) | `2026-11-29T18:40:00Z` | Update on each infrastructure, model, or release change |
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
| GCP Project ID | `ALAI_GCP_PROJECT_ID` | `MISSING` | `MISSING` | Confirm project billing is linked to team credits |
| Billing / Credit Account | — | `MISSING` | `MISSING` | Budget notification configured separately |
| GCP Region | `ALAI_GCP_REGION` | `MISSING` | `MISSING` | Must match Artifact Registry repo and Cloud Run service |
| Artifact Registry Repo (Docker) | `ALAI_ARTIFACT_REPOSITORY` | `MISSING` | `MISSING` | Docker-format repository in `ALAI_GCP_REGION` |
| Existing Staging Backend #1 (`ALCore`) | — | `MISSING` | `MISSING` | Record exact Cloud Run service name & region for `I01` |
| Existing Staging Backend #2 | — | `MISSING` | `MISSING` | Confirm `alai-staging` does not collide with or replace it |
| New Dedicated ALAI Service | `ALAI_CLOUD_RUN_SERVICE` | `alai-staging` | `MISSING` | Dedicated public staging service |
| Exact `ALWeb` Staging Origin | `ALAI_WEB_ORIGIN` | `MISSING` | `MISSING` | Exact `https://host[:port]` from running page (no trailing slash/path) |
| Workload Identity Provider | `ALAI_WORKLOAD_IDENTITY_PROVIDER` | `MISSING` | `MISSING` | Full `projects/<NUMBER>/locations/global/workloadIdentityPools/.../providers/...` |
| Deploy Service Account | `ALAI_DEPLOY_SERVICE_ACCOUNT` | `MISSING` | `MISSING` | Dedicated SA for GitHub OIDC deployment |
| Runtime Service Account | `ALAI_RUNTIME_SERVICE_ACCOUNT` | `MISSING` | `MISSING` | Separate SA attached to `alai-staging` revisions |

### 2.2 Required GCP APIs (G02)

| API | Purpose | Enabled (`YES` / `NO` / `TBD`) |
|---|---|---|
| `run.googleapis.com` | Cloud Run service deployment and traffic management | `TBD` |
| `artifactregistry.googleapis.com` | Docker image storage and digest resolution | `TBD` |
| `secretmanager.googleapis.com` | Server-side `GROQ_API_KEY` injection | `TBD` |
| `iamcredentials.googleapis.com` | OIDC token exchange / SA impersonation | `TBD` |
| `sts.googleapis.com` | Security Token Service for WIF | `TBD` |
| `iam.googleapis.com` | Service account & IAM policy administration | `TBD` |

### 2.3 IAM Bindings & Secret Manager Metadata (G02 — Non-Secret Only)

| Principal / Resource | Role / Setting | Target Scope | Verified (`YES` / `NO`) |
|---|---|---|---|
| Deploy SA (`ALAI_DEPLOY_SERVICE_ACCOUNT`) | `roles/artifactregistry.writer` | Destination Artifact Registry repo | `NO` |
| Deploy SA (`ALAI_DEPLOY_SERVICE_ACCOUNT`) | `roles/run.admin` | Staging project (scope to `alai-staging` post-bootstrap where supported) | `NO` |
| Deploy SA (`ALAI_DEPLOY_SERVICE_ACCOUNT`) | `roles/iam.serviceAccountUser` | Runtime SA (`ALAI_RUNTIME_SERVICE_ACCOUNT`) | `NO` |
| GitHub OIDC `principalSet` (`mortgee-group/agentic_lender`, `refs/heads/main`) | `roles/iam.workloadIdentityUser` | Deploy SA (`ALAI_DEPLOY_SERVICE_ACCOUNT`) | `NO` |
| Runtime SA (`ALAI_RUNTIME_SERVICE_ACCOUNT`) | `roles/secretmanager.secretAccessor` | Single secret `alai-groq-key` | `NO` |
| Cloud Run Service Agent | Same-project image-puller permissions | Intact on Artifact Registry repo | `NO` |

| Secret / Provider Metadata | Value | Notes |
|---|---|---|
| Secret Manager Secret Name | `alai-groq-key` | Mounted into Cloud Run as env var `GROQ_API_KEY` |
| Active Numeric Secret Version (`ALAI_GROQ_SECRET_VERSION`) | `MISSING` | Integer only (e.g., `1`); preserve versions needed by rollback revisions |
| Groq Model | `openai/gpt-oss-120b` | Accessed via `groq/openai/gpt-oss-120b` for all 4 CrewAI agents |
| Groq Quota & Spend Limits Verified | `TBD` | GCP credits do **not** cover Groq usage |
| GCP Budget Notification Configured | `TBD` | Configured on staging project |

### 2.4 GitHub `staging` Environment Variables (G02)

> GitHub environment `staging` must be restricted to branch `main`. All 9 variables are non-secret configuration values; CI holds **no** SA JSON keys and **no** Groq API key.

| # | GitHub Variable Name | Workflow Env Mapping | Required Format / Constraint | Value | Configured (`YES` / `NO`) |
|---|---|---|---|---|---|
| 1 | `ALAI_GCP_PROJECT_ID` | `PROJECT` | Non-empty GCP project ID | `MISSING` | `NO` |
| 2 | `ALAI_GCP_REGION` | `REGION` | Non-empty GCP region | `MISSING` | `NO` |
| 3 | `ALAI_ARTIFACT_REPOSITORY` | `REPO` | Docker-format Artifact Registry repo name | `MISSING` | `NO` |
| 4 | `ALAI_CLOUD_RUN_SERVICE` | `SERVICE` | Must equal `alai-staging` | `alai-staging` | `NO` |
| 5 | `ALAI_WORKLOAD_IDENTITY_PROVIDER` | — | Full `projects/<NUMBER>/...` provider resource name | `MISSING` | `NO` |
| 6 | `ALAI_DEPLOY_SERVICE_ACCOUNT` | — | Deploy SA email | `MISSING` | `NO` |
| 7 | `ALAI_RUNTIME_SERVICE_ACCOUNT` | `RUNTIME_SA` | Runtime SA email | `MISSING` | `NO` |
| 8 | `ALAI_GROQ_SECRET_VERSION` | `GROQ_VERSION` | Positive integer (Secret Manager version) | `MISSING` | `NO` |
| 9 | `ALAI_WEB_ORIGIN` | `WEB_ORIGIN` | Exact `https://...` origin (no path, credentials, query, fragment, trailing slash, or wildcard) | `MISSING` | `NO` |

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
| `ALAI/ai/crew.py` | `A01`, `A05` | Modify | All 4 agents on `get_cloud_llm_groq()`; remove duplicate `@agent`; `output_pydantic=ValuationOutput` | `IN PROGRESS (A01 DONE, A05 PENDING)` |
| `ALAI/app/main.py` | `A02`, `A03`, `A05` | Modify | Offline `ai_health`, `ALWEB_ORIGIN` CORS middleware, typed/fenced `ValuationOutput` parsing | `IN PROGRESS (A02, A03 DONE; A05 PENDING)` |
| `ALAI/pytest.ini` | `A04` | Modify | Register `live_provider` marker | `PENDING` |
| `ALAI/tests/test_llms.py` | `A04` | Modify | Apply `pytestmark = pytest.mark.live_provider` | `PENDING` |
| `ALAI/tests/test_crew_smoke.py` | `A04` | Modify | Add `@pytest.mark.live_provider` to live crew test | `PENDING` |
| `ALAI/tests/test_ai_endpoints.py` | `A02`, `A05` | Modify | Assert offline health fields; test raw, fenced, typed & invalid valuation outputs | `IN PROGRESS (A02 DONE, A05 PENDING)` |
| `ALAI/tests/test_ml_endpoints.py` | `A02` | Modify | Assert offline health response contract | `DONE` |
| `ALAI/tests/test_cors.py` | `A03` | Create | Verify `OPTIONS /api/v1/ml/predict/rf` for allowed & disallowed origins | `DONE` |
| `ALAI/ci/package-api.sh` | `P01` | Create | Allowlisted `git archive` export + `tarfile` inspection (`api.tar.gz`) | `DONE` |
| `ALAI/Dockerfile` | `P02` | Create | Runtime container (`python:3.12-slim-bookworm`, Uvicorn on `${PORT:-8080}`) | `DONE` |
| `ALAI/ci/smoke-ml.py` | `P03` | Create | Stdlib HTTP smoke check: `/api/v1/health`, KNN, and RF predictions | `DONE` |
| `ALAI/ci/read-staging.sh` | `D02a` | Create | Check `main` tip freshness & record single 100%-traffic previous revision | `PENDING` |
| `ALAI/ci/deploy-candidate.sh` | `D02b` | Create | Deploy digest to `alai-staging` with `--tag=candidate` (`--no-traffic` when prior revision exists) | `PENDING` |
| `ALAI/ci/smoke-underwrite.py` | `D03` | Create | Single synthetic `POST /api/v1/ai/underwrite` (235s timeout, no retries) | `PENDING` |
| `ALAI/ci/promote.sh` | `D04a` | Create | Re-verify `main` tip & image digest; route 100% traffic to candidate revision | `PENDING` |
| `ALAI/ci/recover.sh` | `D04c` | Create | Restore verified previous revision / remove failed `candidate` tag on failure | `PENDING` |
| `.github/workflows/alai.yml` | `C01`–`C05`, `D01`–`D04c` | Create / Modify | `ALAI staging` workflow (`scan` → `package` → `deploy` on `main`) | `PENDING` |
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
| **ALCore** (Backend) | `I01` | `AI_SERVICE_URL` (Cloud Run env var on staging Core service) | `https://<host>.run.app` (no trailing slash, no `/api`) | `TBD` | `ALCore/tests/test_ai_underwriting.py` + synthetic `APPLIED` app ID reaching `AI_DELIBERATED`; cold-start time: `TBD` s (Core timeout 200s > crew 180s) | `NOT RUN` |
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
| Serving | `A04` | Register `live_provider` marker for deterministic CI pytest | None | `TBD` | `NOT RUN` | `TBD` |
| Serving | `A05` | Typed/fenced `ValuationOutput` parsing & tests | `A01`, `M03` (for tests) | `Agent` | `PASS` | `python -m pytest -q tests/test_ai_endpoints.py` (8 passed). Typed output takes precedence over raw text. Plain and fenced JSON produce the expected valuation. Invalid text and mismatched fences return HTTP 422. Local model hashes matched `models-v1`. |
| Packaging | `P01` | Allowlisted `ALAI/ci/package-api.sh` | `P02` (for final check) | `Agent` | `PASS` | `ALAI/ci/package-api.sh` created (`bash -n` clean). Verified in isolated Git commit with `ALAI/Dockerfile` (`tar -tzf` lists only allowlisted `app/`, `ai/`, `config.py`, `requirements.txt`, `Dockerfile`, `model-release.json`; rejects existing output path and dummy `ai/.env`). Final live branch export check awaits committed `ALAI/Dockerfile` (`P02`). |
| Packaging | `P02` | Runtime `ALAI/Dockerfile` (`${PORT:-8080}`) | None (models to boot) | `Agent` | `PASS` | `ALAI/Dockerfile` created (`python:3.12-slim-bookworm`, `USER 10001:10001`, `WORKDIR /opt/alai`, single Uvicorn process on `${PORT:-8080}`); assembled context built as `alai-port-test` with `models-v1` KNN/RF artifacts (`pip check` clean) and verified with `PORT=9090` (`GET http://127.0.0.1:9090/api/v1/health` → `HTTP/1.1 200 OK`, `{"status":"ok","groq_key_set":false,"ollama_reachable":false}`). |
| Packaging | `P03` | Stdlib `ALAI/ci/smoke-ml.py` | None (running API to run) | `Agent` | `PASS` | `ALAI/ci/smoke-ml.py` created (`python -m py_compile` clean); verified against running `alai-port-test` container on `http://127.0.0.1:9090` (`health: PASS (status=ok)`, `knn: PASS (model=knn prediction=665584.83)`, `rf: PASS (model=rf prediction=509479.25)`). |
| Cloud Setup | `G01` | Read-only GCP & caller inventory | None | `TBD` | `NOT RUN` | `TBD` |
| Cloud Setup | `G02` | GCP APIs, IAM/WIF, Secret Manager, 9 GitHub vars | `G01` | `TBD` | `NOT RUN` | `TBD` |
| CI/CD | `C01` | Workflow trigger + checksum-pinned Gitleaks `scan` job | `S01` | `TBD` | `NOT RUN` | `TBD` |
| CI/CD | `C02` | `package` job: archive, fetch models, Docker build, offline pytest | `C01`, `S02`, `M03`, `A01`–`A05`, `P01`, `P02` | `TBD` | `NOT RUN` | `TBD` |
| CI/CD | `C03` | Upload separate API & models artifacts (`api_id`, `models_id`) | `C02` | `TBD` | `NOT RUN` | `TBD` |
| CI/CD | `C04` | `deploy` job: `main`-only download by ID & hash verification | `C03`, `G02` | `TBD` | `NOT RUN` | `TBD` |
| CI/CD | `C05` | Local port-9090 smoke check before registry push | `C04`, `P03` | `TBD` | `NOT RUN` | `TBD` |
| Delivery | `D01` | Push tested image & export immutable digest (`IMAGE_REF`) | `C05`, `G02` | `TBD` | `NOT RUN` | `TBD` |
| Delivery | `D02a` | `read-staging.sh`: verify `main` tip & capture previous revision | `D01` | `TBD` | `NOT RUN` | `TBD` |
| Delivery | `D02b` | `deploy-candidate.sh`: deploy candidate revision & tag URL | `D02a` | `TBD` | `NOT RUN` | `TBD` |
| Delivery | `D03` | `smoke-underwrite.py`: live ML + single synthetic Groq underwrite | `D02b` | `TBD` | `NOT RUN` | `TBD` |
| Delivery | `D04a` | `promote.sh`: re-check tip/digest & shift 100% traffic | `D03` | `TBD` | `NOT RUN` | `TBD` |
| Delivery | `D04b` | Verify stable route & publish URL/summary | `D04a` | `TBD` | `NOT RUN` | `TBD` |
| Delivery | `D04c` | `recover.sh`: safe failure recovery & rollback rehearsal | `D02a`–`D04b` | `TBD` | `NOT RUN` | `TBD` |
| Callers | `I01` | Point staging `ALCore` (`AI_SERVICE_URL`) to `alai-staging` | `D04b`, `G01` | `TBD` | `NOT RUN` | `TBD` |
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
