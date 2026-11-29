# ALAI staging deployment
Implementation spec for a 0.5B local coding agent · 28 November 2026

**Dispatch S01 first.** Give the worker one boxed card at a time. Work in a checkout of `mortgee-group/agentic_lender`, from the repository root unless the card names another directory. Implement the cards on a working branch. Merge the delivery workflow only after its main-only steps and recovery path are complete. The maintainer runs cloud and release administration. This document assigns work; it does not represent a live deployment.

## Release contract

| Event | What runs | Observable result |
|---|---|---|
| Maintainer approves a housing-model update | Train KNN and RF locally using the existing Python modules. Publish the two trusted model files to one versioned GitHub Release. Review the tag and two hashes in Git. | An old code revision can select its original model pair. |
| Any branch push, including main | Scan, retrieve and verify the selected models, run offline tests, build-check Docker, upload API and model artifacts to that Actions run. | Two downloads with separate artifact IDs. Failed checks prevent delivery. Tags do not trigger this pipeline. |
| Push resulting from a merge into main | In the same run, download its two artifacts by ID. Assemble a clean Docker context, build, smoke-test and push that image, then deploy by registry digest to staging. | A Google-managed HTTPS service URL. Later releases update its revision. A direct main push also triggers this by GitHub design; use branch rules if all main updates must go through PRs. |
| Staging request | Cloud Run forwards HTTPS to Uvicorn listening on `0.0.0.0:$PORT`. KNN and RF load from disk. Groq provides inference to all four underwriting agents. | ALCore, ALMobile and ALWeb can call the service. Ordinary pushes never train a model or call a paid model provider. Main live acceptance makes one synthetic underwriting request. |

The API artifact is a source package for serving. The model artifact is a pair of fitted Python pipelines. The Docker image in Google Artifact Registry is the deployable assembled from both. The long-lived GitHub **Release** stores the approved models; short-lived **Actions artifacts** record the inputs used by a particular commit. Cloud Run manages container instances, ingress, TLS and scaling. There is no Kubernetes manifest for this design.

## Source and operating decisions

Inspected the supplied ALAI ZIP and the complete GitHub main tree at `1114a619c5723bea0660568e40736de47fa72b71`. The ALAI source, tests, training modules and data files in that tree matched the corresponding ZIP members by Git blob hash. The ZIP also contains an ALAI-local ignore file. I did not inspect the contents of `.env`. The older standalone `alai.yml` assumes committed models, emits a combined artifact only on main, and predates the new test suite. Main has no installed ALAI workflow or Dockerfile at that revision. Use the mobile workflow as the in-repo example.

| Read / reuse | Finding that affects the work |
|---|---|
| `ALAI/config.py`, `ALAI/app/main.py`, `ALAI/ai/tools/valuation_lookup.py` | Startup loads `ml/model/daft_housing_model_knn.joblib` and `ml/model/daft_housing_model_rf.joblib`. The valuation tool also loads RF at import. Both files must exist before pytest collection and before Uvicorn starts. |
| `ALAI/ml/train_daft_housing_model_{knn,rf}.py`, `ALAI/requirements.txt` | Training modules save the complete pipelines. Project pins include scikit-learn 1.5.2, NumPy 1.26.4, pandas 2.2.3 and joblib 1.4.2. Use matching training and serving libraries, including SciPy. |
| `ALAI/ai/crew.py`, `ALAI/ai/llms.py`, `ALAI/ai/config/*.yaml` | Three agents call Groq; the strategist calls Ollama. The affordability method has two consecutive `@agent` decorators. The existing health endpoint probes localhost. |
| `ALAI/tests/{conftest,test_ai_endpoints,test_ml_endpoints,test_valuation_tool,test_llms,test_crew_smoke}.py` | ML tests exercise the real joblib files. Endpoint tests mock the crew. Tests that call live Groq/Ollama and the live crew need separate treatment. The marker `slow` alone misses an unmarked Ollama test. |
| `.github/workflows/mobile.yml` | Existing checksum-pinned Gitleaks install, pinned artifact upload/download, GitHub OIDC/WIF, staging build configuration. Keep Android signing and Firebase distribution credentials out of ALAI CI. |
| `ALCore/app/ai_client.py`, `ALCore/app/main.py` | Existing variable `AI_SERVICE_URL`. Core appends the endpoint path. Its HTTP timeouts are 30 seconds for assessment and 200 for underwriting; ALAI waits 180 seconds for the crew. Core's application-level underwrite operation also checks user role and application lifecycle and persists results. |
| `ALWeb/AL-Web-React-Dashboard/src/services/api.ts`, `.env.example`; `ALMobile/app/build.gradle.kts`, `…/di/NetworkModule.kt` | Existing web and Android API URLs belong to ALCore. Give direct ALAI calls their own base URL. Core tokens stay on the Core client. |

**Public staging contract.** Configure public Cloud Run ingress. Preserve the supplied ALAI API's existing anonymous inference contract, including underwriting. A direct ALAI call computes and returns a result; only the authenticated ALCore application operation records a decision. Anyone who knows the public URL can invoke inference and consume Groq quota. Use synthetic applications in this staging service and a dedicated Groq key/project with limits appropriate for the demo. CORS governs browser access and provides no caller authentication. A future requirement for authenticated ALAI requests would change the caller contract.

**Cost and service defaults.** Reuse the credit-funded staging project, registry region and WIF provider where applicable. Use a distinct service named `alai-staging`; default to request-based CPU, 1 vCPU, 2 GiB, zero minimum instances, maximum one instance, concurrency one, and 240-second Cloud Run request timeout. These are initial settings to measure with the real models. The 180-second crew timeout does not cancel an already-running Python worker thread. Avoid automatic retries for underwriting. The Google credit balance does not cover Groq. Neither a maximum instance count nor this spec guarantees zero charges.

**Source boundary.** Portability of the real model bundle, dependency installation, live Groq access, Google IAM, deployed browser origin, and end-to-end timings require real setup. The two existing Google services were reported by the team. Their cloud resource IDs and permissions were not inspected. The cloud cards target only the new ALAI service, plus a specific staging ALCore environment-variable update by its owner.

## Dispatch order

| Cards | Output | Dependencies |
|---|---|---|
| S01, S02 | Clean inputs and exercise the existing dependency set | Start independently |
| M01, M02, M03 | Publish a local model pair, pin it and fetch it safely | S02 → M01 → M02 → M03 |
| A01–A05 | Groq crew, offline health, browser CORS, deterministic test selection and typed valuation | Start source edits independently; executable API tests need M03 and S02 |
| P01, P02, P03 | API package, Docker recipe, live HTTP checks | P02 before P01 final package check; P03 can start independently |
| G01, G02 | Existing cloud inventory, identity, Groq secret, variables | Admin work can start now |
| C01–C05 | Scan, offline checks, retain and consume both artifacts, verify image | In order; uses M03, A01–A05 and P01–P03 |
| D01–D04c | Push digest, deploy candidate, test underwriting, promote or recover | C05 and G02; in order |
| I01–I03 | Verify each real caller can reach ALAI | After D04b returns the stable URL; caller checks independent |

## Foundation and models

### S01 · Keep local credentials outside Git and release inputs

Copy this card by itself.

~~~~text
S01 / outcome — Keep local credentials outside Git and release inputs.
Ready when — Ready now.
Read / reuse — The main tree lists ALAI/.env. The ZIP carries ALAI/.gitignore. Never print or open the env file for this task.
Write — M/C ALAI/.gitignore. Remove only the Git index entry for ALAI/.env; preserve the developer’s local file.
Change — Add exact ignore lines .env, .env.*, !.env.example, ml/model/*.joblib and .venv/. Preserve existing entries. If tracked, use git rm --cached -- ALAI/.env. Maintainer checks whether any tracked value was real privately and rotates affected credentials before publishing. Do not edit shared history or copy an env file into CI.
Example — Fresh clone of the next commit has no ALAI/.env.
Check — Root: git ls-files -- ALAI/.env prints nothing; git check-ignore ALAI/.env succeeds. Do not show the removed diff or values.
Finish — Stop. Return the scoped patch or evidence, actual result (PASS / FAIL / NOT RUN), and any missing input.
~~~~

### S02 · Verify the runtime dependencies resolve on Python 3.12

Copy this card by itself.

~~~~text
S02 / outcome — Verify the runtime dependencies resolve on Python 3.12.
Ready when — Ready now; Docker needed to execute.
Read / reuse — ALAI/requirements.txt; ai/llms.py uses crewai plus the groq/ model prefix.
Write — Read-only first; M ALAI/requirements.txt only for a reproduced resolver or provider-import error.
Change — Use python:3.12-slim-bookworm (linux/amd64). Use pip install and pip check as in the check. Record resolved Python, scipy, scikit-learn, numpy, pandas and joblib versions. Pin the observed SciPy version alongside the existing ML pins for subsequent local training and serving. If resolver fails, capture the conflicting requirements first. Make the smallest compatible constraint edit and rerun. If a CrewAI provider extra is needed, verify the installed version's supported syntax before editing. Do not loosen ML versions independently of training.
Example — The same requirements can be installed for training and serving. A resolver failure blocks model publication.
Check — Root: docker run --rm --platform linux/amd64 -v "$PWD/ALAI:/src:ro" -w /src python:3.12-slim-bookworm sh -ec 'pip install -q -r requirements.txt && pip check && python -c "import sys,scipy,sklearn,pandas,numpy,joblib; import crewai.llms.cache; from crewai import LLM; print(sys.version,scipy.__version__,sklearn.__version__,pandas.__version__,numpy.__version__,joblib.__version__)"'. Repeat after pinning.
Finish — Stop. Return the scoped patch or evidence, actual result (PASS / FAIL / NOT RUN), and any missing input.
~~~~

### M01 · Publish a locally trained model pair as models-v1

Copy this card by itself.

~~~~text
M01 / outcome — Publish a locally trained model pair as models-v1.
Ready when — S02 verified dependencies. Maintainer has release write access, gh and a local Python 3.12 environment.
Read / reuse — ALAI/config.py and ml/train_daft_housing_model_knn.py and ml/train_daft_housing_model_rf.py. Both read the cleaned CSV and save to ml/model/.
Write — Operator action on local workstation and GitHub Release only; no cloud job.
Change — From ALAI/ create/activate a local venv matching S02, pip install -r requirements.txt, then run:
python -m ml.train_daft_housing_model_knn
python -m ml.train_daft_housing_model_rf
python -m pytest -q tests/test_ml_endpoints.py tests/test_valuation_tool.py
Review the two training reports and compare MAE/R² on the same evaluation split to the currently approved pair when updating. For the first release record the baseline. Record the training commit and resolved ML versions in release notes.
From the repo root, set TAG=models-v1. Use a reviewed commit already pushed to this repository as the release target:
gh release create "$TAG" ALAI/ml/model/daft_housing_model_knn.joblib ALAI/ml/model/daft_housing_model_rf.joblib --target "$(git rev-parse HEAD)" --title "$TAG" --notes-file "$NOTES_FILE" --latest=false
NOTES_FILE is the path to the maintainer’s release notes. If tag or release exists, inspect it and use a new version for a different pair. Do not overwrite assets. Only publish models produced or reviewed by the team; joblib loading executes serialized Python objects.
Example — models-v2 is a new release with both files, even if only RF improved.
Check — Root: gh release view "$TAG" --json tagName,assets --jq '[.tagName,(.assets[] | [.name,.size])]'; both filenames present, sizes > 0. Record sha256sum ALAI/ml/model/*.joblib locally.
Finish — Stop. Return the scoped patch or evidence, actual result (PASS / FAIL / NOT RUN), and any missing input.
~~~~

### M02 · Pin exactly one approved model pair to the code revision

Copy this card by itself.

~~~~text
M02 / outcome — Pin exactly one approved model pair to the code revision.
Ready when — M01 release tag and two locally calculated hashes are available.
Read / reuse — ALAI/config.py owns the two names. No release lock was present in the inspected tree.
Write — C ALAI/model-release.json.
Change — Write JSON with exactly three string keys: tag, knn_sha256, rf_sha256. Use models-v1 and the 64 lowercase hexadecimal SHA-256 values from the approved LOCAL binaries. Never substitute sample hashes. To upgrade, edit all three values in a PR for the selected release.
Example — A fresh checkout can determine its model inputs without asking for the latest release.
Check — Root: python -m json.tool ALAI/model-release.json; compare both values with sha256sum ALAI/ml/model/*.joblib on the model owner’s machine.
Finish — Stop. Return the scoped patch or evidence, actual result (PASS / FAIL / NOT RUN), and any missing input.
~~~~

### M03 · Download and verify the pinned models before Python can load them

Copy this card by itself.

~~~~text
M03 / outcome — Download and verify the pinned models before Python can load them.
Ready when — M02 lock and readable GitHub Release.
Read / reuse — ALAI/model-release.json; config.py expects ml/model/daft_housing_model_{knn,rf}.joblib. Runner has gh, jq and sha256sum.
Write — C ALAI/ci/fetch-models.sh.
Change — Use bash with set -euo pipefail. Interface: bash ALAI/ci/fetch-models.sh DEST from repo root. DEST must be a new directory; fail if it exists. Read tag and both hashes with jq -er. Require tag matching ^models-v[1-9][0-9]*$ and hashes matching ^[a-f0-9]{64}$. Use a temporary directory on the same filesystem as DEST. For each literal name daft_housing_model_knn.joblib and daft_housing_model_rf.joblib run gh release download "$tag" --repo "$GITHUB_REPOSITORY" --pattern "$name" --dir "$tmp". Compare sha256sum to the corresponding lock value and check size > 0. Only after both succeed rename the temporary directory to DEST. Clean the temp directory on failure. The workflow supplies GH_TOKEN with contents:read. A local maintainer can use an authenticated gh session. Never run joblib.load inside this script.
Example — Tampered RF with valid KNN → nonzero exit and no DEST.
Check — Root: GITHUB_REPOSITORY=mortgee-group/agentic_lender bash ALAI/ci/fetch-models.sh "$(mktemp -d)/models". In a temporary copy change only rf_sha256 to 64 zeros; second run must fail and leave destination absent.
Finish — Stop. Return the scoped patch or evidence, actual result (PASS / FAIL / NOT RUN), and any missing input.
~~~~

## Serving and artifact inputs

### A01 · Construct the full underwriting committee with Groq

Copy this card by itself.

~~~~text
A01 / outcome — Construct the full underwriting committee with Groq.
Ready when — Ready for edits; S02 and M03 for execution.
Read / reuse — ALAI/ai/crew.py ALCrew.underwriting_strategist; ai/llms.py get_cloud_llm_groq; tests/test_crew_smoke.py has a real provider call.
Write — M ALAI/ai/crew.py.
Change — Change the strategist's active llm=get_local_llm() to llm=get_cloud_llm_groq(). Remove the unused local factory import and duplicate adjacent @agent on affordability_agent. Retain all four tasks, sequential process, valuation tool and response schema. Leave the separate local helper available to explicit developer tests. Four agent constructors must reference the existing groq/openai/gpt-oss-120b factory.
Example — Creating the committee resolves four agents; its strategist selects the same provider as valuation.
Check — ALAI/: python -m py_compile ai/crew.py; python -c "import ast,pathlib; t=ast.parse(pathlib.Path('ai/crew.py').read_text()); c=[n.func.id for n in ast.walk(t) if isinstance(n,ast.Call) and isinstance(n.func,ast.Name)]; assert c.count('get_cloud_llm_groq')==4 and 'get_local_llm' not in c". Live kickoff is checked in D03.
Finish — Stop. Return the scoped patch or evidence, actual result (PASS / FAIL / NOT RUN), and any missing input.
~~~~

### A02 · Serve a fast health response without a provider call

Copy this card by itself.

~~~~text
A02 / outcome — Serve a fast health response without a provider call.
Ready when — Ready for edits; installed dependencies and verified models for tests.
Read / reuse — ALAI/app/main.py ai_health; tests/test_ai_endpoints.py::test_ai_health_structure and tests/test_ml_endpoints.py::test_health expect the legacy fields.
Write — M ALAI/app/main.py and the two existing health tests.
Change — Remove the HTTP call to localhost:11434 from ai_health only. Return {"status":"ok","groq_key_set":bool(os.getenv("GROQ_API_KEY")),"ollama_reachable":False}. Keep the legacy boolean for older consumers. Do not remove the httpx import, which the ECB helper uses. Extend health tests to assert status, literal false and boolean key presence. A configured key is separately verified by an actual underwriting response on staging.
Example — No provider key → HTTP 200, status ok, groq_key_set false.
Check — ALAI/: python -m pytest -q tests/test_ai_endpoints.py::test_ai_health_structure tests/test_ml_endpoints.py::test_health with verified models present.
Finish — Stop. Return the scoped patch or evidence, actual result (PASS / FAIL / NOT RUN), and any missing input.
~~~~

### A03 · Allow browser JSON requests from the staging ALWeb origin

Copy this card by itself.

~~~~text
A03 / outcome — Allow browser JSON requests from the staging ALWeb origin.
Ready when — Ready for edits; installed dependencies and verified models for tests.
Read / reuse — ALAI/app/main.py app = FastAPI(...); ALCore/app/main.py uses FastAPI CORSMiddleware. No ALAI CORS wiring exists in the snapshot.
Write — M ALAI/app/main.py; C ALAI/tests/test_cors.py.
Change — Read ALWEB_ORIGIN at API startup. When it is a nonempty string, install CORSMiddleware with allow_origins=[origin], allow_methods=["GET","POST"], allow_headers=["Content-Type"], allow_credentials=False. Operator supplies a single exact HTTPS origin without trailing slash; empty skips middleware. Test with a fixture that sets origin before importing/reloading the app, and restores the app after the test. Use OPTIONS /api/v1/ml/predict/rf with Origin, Access-Control-Request-Method: POST and Access-Control-Request-Headers: content-type. Check both allowed and different origins.
Example — Configured https://web.example.org receives Access-Control-Allow-Origin: https://web.example.org; https://other.example.org receives no allow-origin header.
Check — ALAI/: python -m pytest -q tests/test_cors.py.
Finish — Stop. Return the scoped patch or evidence, actual result (PASS / FAIL / NOT RUN), and any missing input.
~~~~

### A04 · Run deterministic CI tests without Groq or Ollama

Copy this card by itself.

~~~~text
A04 / outcome — Run deterministic CI tests without Groq or Ollama.
Ready when — Ready now.
Read / reuse — ALAI/pytest.ini, tests/test_llms.py, tests/test_crew_smoke.py. tests/test_ai_endpoints.py mocks ALCrew; tests/test_valuation_tool.py uses real RF.
Write — M ALAI/pytest.ini, ALAI/tests/test_llms.py, ALAI/tests/test_crew_smoke.py.
Change — Register a live_provider marker. In test_llms.py add pytestmark = pytest.mark.live_provider. In test_crew_smoke.py mark the real crew test with @pytest.mark.live_provider and retain its existing markers. Keep all tests discoverable and leave the default local test selection intact. CI runs python -m pytest -q -m 'not live_provider'. The deterministic tests must still cover underwriting wiring and actual KNN/RF predictions.
Example — CI selection contains test_underwrite_returns_response and test_predict_knn; excludes test_ollama_responds and test_crew_runs_end_to_end.
Check — ALAI/ with models: python -m pytest --collect-only -q -m "not live_provider"; then python -m pytest -q -m "not live_provider".
Finish — Stop. Return the scoped patch or evidence, actual result (PASS / FAIL / NOT RUN), and any missing input.
~~~~

### A05 · Accept structured valuation output from the Groq underwriting task

Copy this card by itself.

~~~~text
A05 / outcome — Accept structured valuation output from the Groq underwriting task.
Ready when — Ready for edits; A01 and verified models for test execution.
Read / reuse — ALAI/ai/crew.py valuation_task; ai/models.py ValuationOutput; app/main.py underwrite parses task_outputs[1].raw and checks four backticks; tests/test_ai_endpoints.py already provides a raw JSON fixture with task1.pydantic = None.
Write — M ALAI/ai/crew.py, ALAI/app/main.py, ALAI/tests/test_ai_endpoints.py.
Change — Add output_pydantic=ValuationOutput to valuation_task. In underwrite prefer task_outputs[1].pydantic when isinstance(value, ValuationOutput). Otherwise strip whitespace from raw text, unwrap a complete Markdown code fence for JSON if present (matching opening and closing lines), and validate with ValuationOutput.model_validate_json. Return model_dump() in agent_outputs["valuation"]. Keep the existing 422 behavior for invalid valuation data. Extend the existing mock endpoint test with raw JSON, fenced JSON and typed instances; a bogus raw value with no typed instance must fail. Do not hardcode the lending decision.
Example — A standard three-backtick json block and the existing plain JSON fixture produce the same valuation dict.
Check — ALAI/: python -m pytest -q tests/test_ai_endpoints.py.
Finish — Stop. Return the scoped patch or evidence, actual result (PASS / FAIL / NOT RUN), and any missing input.
~~~~

### P01 · Export an API artifact from a reviewed allowlist

Copy this card by itself.

~~~~text
P01 / outcome — Export an API artifact from a reviewed allowlist.
Ready when — P02 Dockerfile exists for the final export check.
Read / reuse — ALAI/app, ALAI/ai (including both YAML config files), ALAI/config.py, requirements.txt, model-release.json, Dockerfile. No API artifact packer exists.
Write — C ALAI/ci/package-api.sh.
Change — From repo root accept one output archive path. Use set -euo pipefail and git archive --format=tar.gz --output="$1" HEAD:ALAI -- app ai config.py requirements.txt Dockerfile model-release.json. Require the output does not yet exist. Inspect tar members before accepting: inside app and ai accept only .py and .yaml files or directories, outside accept only the four named top-level files. Reject symlinks, hardlinks, devices, absolute paths and .. components. Never copy .env, models, tests, datasets, WIF credentials or the checkout. Use Python tarfile for the allowlist check. Use a committed worktree revision for git archive.
Example — api.tar.gz contains ai/config/tasks.yaml and model-release.json. It contains neither a .joblib file nor the training CSV.
Check — Root after committing the Dockerfile and lock in the working branch: bash ALAI/ci/package-api.sh "$(mktemp -d)/api.tar.gz". Inspect tar -tzf on that output. Repeat on an isolated commit with a dummy ai/.env file and require rejection.
Finish — Stop. Return the scoped patch or evidence, actual result (PASS / FAIL / NOT RUN), and any missing input.
~~~~

### P02 · Boot the API from an assembled runtime context

Copy this card by itself.

~~~~text
P02 / outcome — Boot the API from an assembled runtime context.
Ready when — Ready now for recipe; actual model pair needed to start it.
Read / reuse — ALAI/config.py resolves ml/model paths relative to config.py. app.main:app is the Uvicorn target.
Write — C ALAI/Dockerfile.
Change — Use this runtime recipe. The builder supplies a clean directory containing these inputs.
FROM python:3.12-slim-bookworm
WORKDIR /opt/alai
ENV PYTHONUNBUFFERED=1 PYTHONDONTWRITEBYTECODE=1 HOME=/tmp OTEL_SDK_DISABLED=true CREWAI_DISABLE_TRACING=true
COPY requirements.txt ./
RUN python -m pip install --no-cache-dir -r requirements.txt && python -m pip check
COPY app/ ./app/
COPY ai/ ./ai/
COPY config.py model-release.json ./
COPY ml/model/daft_housing_model_knn.joblib ml/model/daft_housing_model_rf.joblib ./ml/model/
USER 10001:10001
EXPOSE 8080
CMD ["sh","-c","exec python -m uvicorn app.main:app --host 0.0.0.0 --port ${PORT:-8080}"]
The port is a numeric environment value. Supply one server process.
Example — Setting PORT=9090 makes the process listen on 9090.
Check — In the assembled context run docker build -t alai-port-test . then docker run --rm -e PORT=9090 -p 127.0.0.1:9090:9090 alai-port-test. GET http://127.0.0.1:9090/api/v1/health must return 200. C05 automates it.
Finish — Stop. Return the scoped patch or evidence, actual result (PASS / FAIL / NOT RUN), and any missing input.
~~~~

### P03 · Check health and real KNN/RF inference by HTTP

Copy this card by itself.

~~~~text
P03 / outcome — Check health and real KNN/RF inference by HTTP.
Ready when — Ready now for implementation; a running API for execution.
Read / reuse — ALAI/tests/conftest.py sample_property; app/main.py predict_knn and predict_rf return model and prediction.
Write — C ALAI/ci/smoke-ml.py.
Change — Accept a single origin argument, strip trailing slash. Use stdlib urllib.request, json, time, math. Poll GET /api/v1/health up to 120 seconds at 2-second intervals with a 5-second request timeout; require JSON status == "ok". POST application/json once each to /api/v1/ml/predict/knn and /api/v1/ml/predict/rf. Use {"county":"Dublin","floor_area":110,"bedrooms":3,"bathrooms":2,"year_built":2005,"property_type":"DETACHED","ber_rating":"B2"}. Require HTTP 200, matching model label and finite positive numeric prediction. Fail nonzero on timeout or wrong output. Print only the three check outcomes.
Example — A server that returns 200 for health but fails RF must fail this check.
Check — Root: python -m py_compile ALAI/ci/smoke-ml.py; python ALAI/ci/smoke-ml.py http://127.0.0.1:9090 against the P02 image.
Finish — Stop. Return the scoped patch or evidence, actual result (PASS / FAIL / NOT RUN), and any missing input.
~~~~

## Cloud setup · maintainer cards

### G01 · Identify the existing staging resources and intended callers

Copy this card by itself.

~~~~text
G01 / outcome — Identify the existing staging resources and intended callers.
Ready when — Ready now for a maintainer with read access.
Read / reuse — Existing mobile workflow uses GCP_PROJECT_ID and GCP_WORKLOAD_IDENTITY_PROVIDER; ALCore/app/ai_client.py reads AI_SERVICE_URL.
Write — Read-only cloud and GitHub inventory. Do not enumerate secret values.
Change — Identify project, region and Docker Artifact Registry repository using gcloud run services list --project="$PROJECT" and gcloud artifacts repositories list --project="$PROJECT". Confirm project billing is linked to the team's credits. Record existing backend service names and the exact ALWeb staging origin from its running page (scheme plus host and optional port). Verify alai-staging will be a dedicated service distinct from both existing backends. Locate the team WIF provider and deployment/runtime service accounts; mark missing resources for G02. Return variable names and non-secret values, or MISSING. Project and region seen in client defaults are hints only.
Example — Two existing backends listed; a new ALAI service name can be selected without replacing either one.
Check — Maintainer confirms concrete project, region, Artifact Registry repository, staging ALCore service, browser origin, WIF provider and credit account. Do not infer a deployed hostname from repository defaults.
Finish — Stop. Return the scoped patch or evidence, actual result (PASS / FAIL / NOT RUN), and any missing input.
~~~~

### G02 · Authorize staging-only delivery and configure the external Groq key

Copy this card by itself.

~~~~text
G02 / outcome — Authorize staging-only delivery and configure the external Groq key.
Ready when — G01 inventory; maintainer access to staging project and repository settings.
Read / reuse — Existing GitHub OIDC pattern in .github/workflows/mobile.yml; AL-AI reads GROQ_API_KEY server-side.
Write — Operator settings in existing GCP project and GitHub staging environment. No tracked credential files.
Change — Enable run.googleapis.com, artifactregistry.googleapis.com, secretmanager.googleapis.com, iamcredentials.googleapis.com, sts.googleapis.com and iam.googleapis.com as needed. Reuse or create a Docker-format repository in the chosen region. Use a dedicated deploy SA and separate runtime SA. Bind roles/artifactregistry.writer to deploy SA on the destination repo; grant Cloud Run deployment rights in staging (run.admin for creating/configuring this public service), plus roles/iam.serviceAccountUser on the runtime SA. Scope to the service where supported after bootstrap. Keep same-project image-puller service-agent permissions intact. Grant runtime SA roles/secretmanager.secretAccessor on the single secret alai-groq-key. Add the Groq key privately in Secret Manager and select a numeric secret version. Check the Groq project allows openai/gpt-oss-120b and has inference quota.
Authorize GitHub WIF impersonation of deploy SA only for the intended GitHub org/repo and refs/heads/main; verify the provider mapping/condition or use a dedicated restricted provider if the shared one cannot enforce this. Use roles/iam.workloadIdentityUser and an exact repository-restricted principalSet binding. Keep any existing shared provider intact. Restrict GitHub environment staging to main.
Create staging environment variables ALAI_GCP_PROJECT_ID, ALAI_GCP_REGION, ALAI_ARTIFACT_REPOSITORY, ALAI_CLOUD_RUN_SERVICE (= alai-staging), ALAI_WORKLOAD_IDENTITY_PROVIDER (full projects/NUMBER/... provider name), ALAI_DEPLOY_SERVICE_ACCOUNT, ALAI_RUNTIME_SERVICE_ACCOUNT, ALAI_GROQ_SECRET_VERSION (integer) and ALAI_WEB_ORIGIN (exact browser origin). Enable public Cloud Run invoker-check configuration only on ALAI. Configure a project budget notification and review Groq account limits separately.
Example — CI has no service-account JSON and no Groq key. The running revision resolves GROQ_API_KEY through Secret Manager.
Check — Use gcloud artifacts repositories describe, gcloud iam service-accounts get-iam-policy, gcloud secrets get-iam-policy and gcloud secrets versions list (metadata only). Confirm the nine variables exist; D01 and D03 exercise actual identities and provider access.
Finish — Stop. Return the scoped patch or evidence, actual result (PASS / FAIL / NOT RUN), and any missing input.
~~~~

## GitHub Actions cards

### C01 · Trigger ALAI CI for branch pushes and scan delivery inputs

Copy this card by itself.

~~~~text
C01 / outcome — Trigger ALAI CI for branch pushes and scan delivery inputs.
Ready when — S01.
Read / reuse — Root .github/workflows/mobile.yml secret_scan job has checkout SHA, checksum-pinned Gitleaks 8.30.1 install and redaction flags. No installed ALAI workflow at the reference revision.
Write — C .github/workflows/alai.yml.
Change — Use workflow name ALAI staging, on.push.branches: ['**'], top-level permissions: {contents: read}. Add job scan on ubuntu-24.04. Copy the full-history checkout and checksum-pinned Gitleaks CLI install steps from mobile.yml. Use Gitleaks default detectors with redacted output for the checked out ALAI tree and ALAI workflow, plus the pushed Git history scoped to those paths; no unrelated Android test exceptions. No pull_request_target, tag, release or schedule trigger. Preserve the existing mobile and WhatsApp workflows. If a historic finding is confirmed and rotated, have the maintainer document a narrow reviewed exception for that exact finding. Never disable the scanner globally.
Example — Pushing a feature branch and a merge to main both start scan; publishing models-v1 does not.
Check — Root: actionlint .github/workflows/alai.yml. On a feature branch confirm scan completes, displays no raw secrets and creates no GCP login.
Finish — Stop. Return the scoped patch or evidence, actual result (PASS / FAIL / NOT RUN), and any missing input.
~~~~

### C02 · Verify and test the two inputs before upload

Copy this card by itself.

~~~~text
C02 / outcome — Verify and test the two inputs before upload.
Ready when — C01, S02, M03, A01–A05, P01, P02.
Read / reuse — ALAI/ci/fetch-models.sh, package-api.sh, ALAI/tests, ALAI/Dockerfile. This job provides inputs to two later upload steps.
Write — M .github/workflows/alai.yml; add job package after scan.
Change — Use ubuntu-24.04, needs: scan, timeout-minutes: 45, contents: read. Checkout using actions/checkout@d23441a48e516b6c34aea4fa41551a30e30af803 with persist-credentials: false. Set GH_TOKEN to github.token on the model fetch step only. From root:
mkdir -p "$RUNNER_TEMP/alai/context/ml"
bash ALAI/ci/package-api.sh "$RUNNER_TEMP/alai/api.tar.gz"
bash ALAI/ci/fetch-models.sh "$RUNNER_TEMP/alai/context/ml/model"
tar -xzf "$RUNNER_TEMP/alai/api.tar.gz" -C "$RUNNER_TEMP/alai/context"
docker build --platform linux/amd64 -t "alai-ci:$GITHUB_SHA" "$RUNNER_TEMP/alai/context"
docker run --rm --network none -v "$PWD/ALAI/tests:/opt/alai/tests:ro" -v "$PWD/ALAI/pytest.ini:/opt/alai/pytest.ini:ro" "alai-ci:$GITHUB_SHA" python -m pytest -p no:cacheprovider -q -m "not live_provider" tests
No .env mount, no cloud credentials. Test files are mounted from the tested checkout and excluded from the shipped image. The API's ECB fallback permits offline assess testing. Docker build must stop on dependency errors.
Example — A release file with a mismatched hash prevents Docker/pytest. Broken mocked underwriting prevents both uploads.
Check — Root: actionlint .github/workflows/alai.yml. Run on a branch with the real lock. Logs show a successful docker build, KNN/RF and mocked underwriting tests, and deselected live tests.
Finish — Stop. Return the scoped patch or evidence, actual result (PASS / FAIL / NOT RUN), and any missing input.
~~~~

### C03 · Store both verified inputs as separate Actions artifacts

Copy this card by itself.

~~~~text
C03 / outcome — Store both verified inputs as separate Actions artifacts.
Ready when — C02 package job has passed and its runner still has alai/api.tar.gz and context/ml/model/.
Read / reuse — Use the upload action already pinned in .github/workflows/mobile.yml.
Write — M .github/workflows/alai.yml at end of package job.
Change — Append two actions/upload-artifact@cf430e030ddbb5b0abf93d22962f4752f3646cd9 steps to package. For id api, name alai-api-${{ github.sha }}-${{ github.run_attempt }}, path ${{ runner.temp }}/alai/api.tar.gz. For id models, name alai-models-${{ github.sha }}-${{ github.run_attempt }}, path ${{ runner.temp }}/alai/context/ml/model/*.joblib. Use if-no-files-found: error and retention-days: 3 for both. Require exactly the two known nonempty files before uploading models. Add package.outputs.api_id = ${{ steps.api.outputs.artifact-id }} and models_id = ${{ steps.models.outputs.artifact-id }}. Both uploads run on every successful branch push. Failure of either step fails package even if one upload already exists.
Example — GitHub Actions run shows separate API and models downloads. A partial upload cannot start delivery.
Check — Root: actionlint .github/workflows/alai.yml. Inspect a successful branch run with gh api repos/OWNER/REPO/actions/runs/RUN_ID/artifacts --jq '.artifacts[] | [.id,.name,.size_in_bytes]'; expect two distinct nonempty ALAI artifacts.
Finish — Stop. Return the scoped patch or evidence, actual result (PASS / FAIL / NOT RUN), and any missing input.
~~~~

### C04 · Assemble the main build from that run’s artifact IDs

Copy this card by itself.

~~~~text
C04 / outcome — Assemble the main build from that run’s artifact IDs.
Ready when — C03 exposes api_id and models_id. G02 variables exist before live delivery.
Read / reuse — package job exports two artifact IDs; api.tar.gz contains model-release.json.
Write — M .github/workflows/alai.yml; add deploy job.
Change — Add job deploy: needs: package; if: github.event_name == 'push' && github.ref == 'refs/heads/main'; runs-on: ubuntu-24.04; timeout-minutes: 45; environment: staging; permissions: {contents: read, id-token: write}. Job concurrency group alai-staging, cancel-in-progress: false. Use the package checkout action pin and persist-credentials: false for helper scripts; build context lives under RUNNER_TEMP. Create context/ml/model. Download API and model artifacts with two actions/download-artifact@37930b1c2abaa49bbe596cd826c3c89aef350131 steps, each passing a single artifact-ids input from needs.package.outputs and merge-multiple: true. Download API to ${{ runner.temp }}/in-api; models to ${{ runner.temp }}/context/ml/model. Extract in-api/api.tar.gz to context. Recalculate both SHA-256 values from context/ml/model and require equality with context/model-release.json's knn_sha256 and rf_sha256. Compare archived lock and checked-out ALAI/model-release.json using cmp. Never use a latest-by-name lookup, workflow from another branch or a fresh Release download in deploy. If artifacts expired, rerun all jobs for that commit.
Example — Two branch runs select different model tags. Main consumes only the two IDs emitted by its own package job.
Check — Root: actionlint .github/workflows/alai.yml. Confirm download logs match the two IDs listed by package. On an ordinary branch deploy is skipped. An expired artifact fails before any push.
Finish — Stop. Return the scoped patch or evidence, actual result (PASS / FAIL / NOT RUN), and any missing input.
~~~~

### C05 · Verify the exact delivery image locally before any registry push

Copy this card by itself.

~~~~text
C05 / outcome — Verify the exact delivery image locally before any registry push.
Ready when — C04 creates RUNNER_TEMP/context; P03 smoke harness exists.
Read / reuse — ALAI/ci/smoke-ml.py; Uvicorn entry point in the artifact Dockerfile.
Write — M .github/workflows/alai.yml at end of deploy job.
Change — Build exactly once in the deploy job:
docker build --platform linux/amd64 --label "org.opencontainers.image.revision=$GITHUB_SHA" -t "alai-delivery:$GITHUB_SHA" "$RUNNER_TEMP/context"
Start that image in a shell step with set -euo pipefail:
cid=$(docker run -d -p 127.0.0.1:9090:9090 -e PORT=9090 "alai-delivery:$GITHUB_SHA")
trap 'docker rm -f "$cid" >/dev/null' EXIT
python ALAI/ci/smoke-ml.py http://127.0.0.1:9090
Only this image ID may be tagged and pushed by D01. Build context must contain no GitHub credentials. A missing model is a failed delivery even when a locally installed service would run.
Example — Changing the runtime to bind a hardcoded port causes the check on port 9090 to fail.
Check — Root: actionlint .github/workflows/alai.yml. CI log shows a successful health, KNN and RF check before the first GCP auth step.
Finish — Stop. Return the scoped patch or evidence, actual result (PASS / FAIL / NOT RUN), and any missing input.
~~~~

## Staging delivery

### D01 · Publish the smoke-tested delivery image and capture its digest

Copy this card by itself.

~~~~text
D01 / outcome — Publish the smoke-tested delivery image and capture its digest.
Ready when — C05 passed and G02 grants are active.
Read / reuse — Reuse mobile.yml Google auth pin and WIF inputs. gcloud setup pin below resolved from upstream v3.
Write — M .github/workflows/alai.yml, deploy job only.
Change — Map these vars to job env: PROJECT=ALAI_GCP_PROJECT_ID, REGION=ALAI_GCP_REGION, REPO=ALAI_ARTIFACT_REPOSITORY, SERVICE=ALAI_CLOUD_RUN_SERVICE, RUNTIME_SA=ALAI_RUNTIME_SERVICE_ACCOUNT, GROQ_VERSION=ALAI_GROQ_SECRET_VERSION, WEB_ORIGIN=ALAI_WEB_ORIGIN. Use vars.<name> expressions, fail if any are empty. Require SERVICE == alai-staging, numeric GROQ_VERSION, and WEB_ORIGIN to be an HTTPS origin with no path, credentials, query, fragment or wildcard. Use google-github-actions/auth@7c6bc770dae815cd3e89ee6cdf493a5fab2cc093 with workload_identity_provider and service_account from ALAI_WORKLOAD_IDENTITY_PROVIDER and ALAI_DEPLOY_SERVICE_ACCOUNT. Then google-github-actions/setup-gcloud@aa5489c8933f4cc7a4f7d45035b3b1440c9c10db.
Use set -euo pipefail. Set host="$REGION-docker.pkg.dev", base="$host/$PROJECT/$REPO/alai", tag="$base:$GITHUB_SHA-$GITHUB_RUN_ID-$GITHUB_RUN_ATTEMPT". Run gcloud auth configure-docker "$host" --quiet, docker tag "alai-delivery:$GITHUB_SHA" "$tag", docker push "$tag". Resolve with gcloud artifacts docker images describe "$tag" --format='value(image_summary.digest)' --project="$PROJECT". Require ^sha256:[0-9a-f]{64}$; export IMAGE_REF=$base@$digest through GITHUB_ENV. Do not rebuild the image or substitute latest.
Example — Two reruns get distinct tags. Each deployment selects the immutable digest of the image that passed C05.
Check — Root: actionlint .github/workflows/alai.yml. Compare registry describe digest with IMAGE_REF and with the deployed revision in D04a.
Finish — Stop. Return the scoped patch or evidence, actual result (PASS / FAIL / NOT RUN), and any missing input.
~~~~

### D02a · Record the current main head and last serving staging revision

Copy this card by itself.

~~~~text
D02a / outcome — Record the current main head and last serving staging revision.
Ready when — D01 auth and digest exist.
Read / reuse — GitHub ref API, Cloud Run services list/describe; checkout contains the push SHA.
Write — C ALAI/ci/read-staging.sh; M .github/workflows/alai.yml to call it.
Change — Use this complete script from repo root; the workflow invokes it as step id state, with GH_TOKEN=github.token and the mapped PROJECT, REGION, SERVICE values:
set -euo pipefail
tip=$(gh api "repos/$GITHUB_REPOSITORY/git/ref/heads/main" --jq .object.sha)
if [[ "$tip" != "$GITHUB_SHA" ]]; then
  echo 'current=false' >> "$GITHUB_OUTPUT"
  exit 0
fi
records=$(gcloud run services list --project="$PROJECT" --region="$REGION" --platform=managed --format=json)
count=$(jq -er --arg n "$SERVICE" '[.[] | select(.metadata.name==$n)] | length' <<<"$records")
previous=''
if [[ "$count" == 1 ]]; then
  data=$(gcloud run services describe "$SERVICE" --project="$PROJECT" --region="$REGION" --format=json)
  previous=$(jq -er '[.status.traffic[] | select((.percent // 0)>0)] | if length==1 and .[0].percent==100 then .[0].revisionName // error("no revision") else error("split traffic") end' <<<"$data")
elif [[ "$count" != 0 ]]; then
  exit 1
fi
printf 'current=true\nprevious=%s\n' "$previous" >> "$GITHUB_OUTPUT"
Use id state's current and previous outputs in the candidate step. A nonzero list/describe exit must fail the job.
Example — A read permission error fails. An empty successful inventory gives previous="" for bootstrap.
Check — Root: bash -n ALAI/ci/read-staging.sh && actionlint .github/workflows/alai.yml. A split 90/10 service aborts before deploy.
Finish — Stop. Return the scoped patch or evidence, actual result (PASS / FAIL / NOT RUN), and any missing input.
~~~~

### D02b · Create a candidate revision and expose its test URL

Copy this card by itself.

~~~~text
D02b / outcome — Create a candidate revision and expose its test URL.
Ready when — D02a returns current=true, previous revision name or empty.
Read / reuse — Cloud Run service alai-staging, Secret Manager alai-groq-key and verified Docker digest.
Write — C ALAI/ci/deploy-candidate.sh; M .github/workflows/alai.yml to call it.
Change — Use step id candidate, if: steps.state.outputs.current == 'true'. Set PREVIOUS from steps.state.outputs.previous and map other vars from D01. Call the script using bash:
set -euo pipefail
g=(--project="$PROJECT" --region="$REGION")
flags=()
if [[ -n "$PREVIOUS" ]]; then flags+=(--no-traffic); fi
gcloud run deploy "$SERVICE" "${g[@]}" --platform=managed --image="$IMAGE_REF" \
  --service-account="$RUNTIME_SA" --ingress=all --no-invoker-iam-check --port=8080 \
  --cpu=1 --memory=2Gi --cpu-throttling --min=0 --max=1 --concurrency=1 --timeout=240s \
  --update-secrets="GROQ_API_KEY=alai-groq-key:$GROQ_VERSION" \
  --update-env-vars="ALWEB_ORIGIN=$WEB_ORIGIN" --tag=candidate "${flags[@]}" --quiet
data=$(gcloud run services describe "$SERVICE" "${g[@]}" --format=json)
jq -e 'any(.status.conditions[]; .type=="Ready" and .status=="True")' <<<"$data" >/dev/null
r=$(jq -er '.status.traffic[] | select(.tag=="candidate") | .revisionName' <<<"$data")
url=$(jq -er '.status.traffic[] | select(.tag=="candidate") | .url' <<<"$data")
base=$(jq -er '.status.url' <<<"$data")
printf 'revision=%s\ncandidate_url=%s\nservice_url=%s\n' "$r" "$url" "$base" >> "$GITHUB_OUTPUT"
Insert [[ -n "$r" && "$url" == https://* && "$base" == https://* ]] immediately before printf. Before retrying a timed-out deploy read the observed tag, image digest and traffic. The first revision receives traffic immediately; wait for the real smoke test before configuring callers.
Example — An existing service retains its stable route while the candidate tag receives smoke traffic.
Check — Root: bash -n ALAI/ci/deploy-candidate.sh && actionlint .github/workflows/alai.yml. Compare tag URL and stable URL in the service description; expect different HTTPS origins.
Finish — Stop. Return the scoped patch or evidence, actual result (PASS / FAIL / NOT RUN), and any missing input.
~~~~

### D03 · Prove underwriting works through the deployed API

Copy this card by itself.

~~~~text
D03 / outcome — Prove underwriting works through the deployed API.
Ready when — D02a returned current=true and D02b returned candidate_url. Groq quota and secret are available.
Read / reuse — tests/conftest.py sample_underwrite_inputs; app/main.py UnderwriteRequest and UnderwriteResponse; ai/models.py UnderwritingDecision.
Write — C ALAI/ci/smoke-underwrite.py; M .github/workflows/alai.yml deploy job.
Change — Run python ALAI/ci/smoke-ml.py "$CANDIDATE_URL" first. Then make exactly one POST from the new stdlib Python script to candidate_url.rstrip("/") + "/api/v1/ai/underwrite", Content-Type application/json, timeout 235 seconds, no automatic retry. Candidate URL is the public revision tag output, not the stable URL. Use this literal synthetic request:
{"applicationId":"STAGING-SYNTHETIC","householdAnnualGrossIncome":95000,"existingDebtLiabilities":12000,"deposit":80000,"requestedMortgageTerm":30,"sellerAskingPrice":520000,"requestedLoanAmount":440000,"property":{"county":"Dublin","floor_area":110,"bedrooms":3,"bathrooms":2,"year_built":2005,"property_type":"DETACHED","ber_rating":"B2"}}
Require HTTP 200, matching applicationId, decision in APPROVE / CONDITIONALLY APPROVE / DECLINE, risk_rating integer 1..5, nonempty credit_memo, lifecycleStatus AI_DELIBERATED, valuation.predicted_value finite positive inside agent_outputs, and affordability and market_research entries. Print status, elapsed time and pass/fail only. Do not force an expected lending verdict. JSON validation, 422, 429, provider error or timeout fails delivery. Do not send a second underwriting request after an ambiguous timeout. Use only synthetic data for the live check; unit tests still mock Groq. Gate both candidate checks on steps.state.outputs.current == 'true'.
Example — Health passes and Groq rejects the key → no promotion. A 200 carrying an empty valuation also fails.
Check — Root: python -m py_compile ALAI/ci/smoke-underwrite.py && actionlint .github/workflows/alai.yml. In staging expect all three ML/health checks and one successful structured underwrite. Review failed first-deploy conditions using D04c recovery.
Finish — Stop. Return the scoped patch or evidence, actual result (PASS / FAIL / NOT RUN), and any missing input.
~~~~

### D04a · Route staging traffic to the tested candidate

Copy this card by itself.

~~~~text
D04a / outcome — Route staging traffic to the tested candidate.
Ready when — D03 live underwriting and candidate ML checks passed.
Read / reuse — outputs of steps.state and steps.candidate in deploy job; IMAGE_REF from D01.
Write — C ALAI/ci/promote.sh; M .github/workflows/alai.yml to call it.
Change — Run after D03 success only. Set GH_TOKEN=github.token, REVISION from steps.candidate.outputs.revision and the D01 env. In bash with set -euo pipefail:
args=(--project="$PROJECT" --region="$REGION")
tip=$(gh api "repos/$GITHUB_REPOSITORY/git/ref/heads/main" --jq .object.sha)
if [[ "$tip" != "$GITHUB_SHA" ]]; then
  echo 'promoted=false' >> "$GITHUB_OUTPUT"
  echo 'Superseded before promotion' >> "$GITHUB_STEP_SUMMARY"
  exit 0
fi
data=$(gcloud run services describe "$SERVICE" "${args[@]}" --format=json)
jq -e --arg r "$REVISION" 'any(.status.traffic[]; .tag=="candidate" and .revisionName==$r)' <<<"$data" >/dev/null
observed=$(gcloud run revisions describe "$REVISION" "${args[@]}" --format='value(status.imageDigest)')
want=${IMAGE_REF##*@}
[[ "$want" == sha256:* && "${observed##*@}" == "$want" ]]
gcloud run services update-traffic "$SERVICE" "${args[@]}" --to-revisions="$REVISION=100" --quiet
echo 'promoted=true' >> "$GITHUB_OUTPUT"
Give the calling step id promote. If the traffic call reports an uncertain result, recover by observing live state as specified on D04c.
Example — New main SHA during the smoke check → promoted=false and no traffic mutation by this step.
Check — Root: bash -n ALAI/ci/promote.sh && actionlint .github/workflows/alai.yml. Verify an intentionally superseded run reports skipped promotion.
Finish — Stop. Return the scoped patch or evidence, actual result (PASS / FAIL / NOT RUN), and any missing input.
~~~~

### D04b · Verify the stable route and hand its URL to caller teams

Copy this card by itself.

~~~~text
D04b / outcome — Verify the stable route and hand its URL to caller teams.
Ready when — D04a promoted=true; D02b returned revision, service_url.
Read / reuse — ALAI/ci/smoke-ml.py takes the origin. package job supplies api_id and models_id.
Write — M .github/workflows/alai.yml deploy job; add step id stable.
Change — Run only when steps.promote.outputs.promoted == 'true'. Set REVISION, SERVICE_URL, PREVIOUS from the candidate/state outputs. Get gcloud run services describe "$SERVICE" --project="$PROJECT" --region="$REGION" --format=json. With jq require [.status.traffic[] | select((.percent // 0)>0)] contains one element with revisionName equal to REVISION and percent 100. Run python ALAI/ci/smoke-ml.py "$SERVICE_URL". On success append the stable URL, revision, previous revision, IMAGE_REF, GITHUB_SHA, both package artifact IDs, and model tag from RUNNER_TEMP/context/model-release.json to GITHUB_STEP_SUMMARY. Never use the candidate URL for client configuration.
Example — A successful merge has one summary URL shared by all callers.
Check — Root: actionlint .github/workflows/alai.yml. Confirm the service URL still works when a second revision is deployed; run health and KNN/RF against that URL.
Finish — Stop. Return the scoped patch or evidence, actual result (PASS / FAIL / NOT RUN), and any missing input.
~~~~

### D04c · Recover a failed rollout without moving unrelated traffic

Copy this card by itself.

~~~~text
D04c / outcome — Recover a failed rollout without moving unrelated traffic.
Ready when — D02a through D04b connected; previous revision, if any, captured before deployment.
Read / reuse — steps.state, steps.candidate, steps.promote, steps.stable; deploy job concurrency alai-staging.
Write — M .github/workflows/alai.yml; C ALAI/ci/recover.sh.
Change — Add a recovery step with if: failure() && steps.state.outputs.current == 'true'. Pass PREVIOUS, candidate REVISION, EXPECTED_IMAGE=IMAGE_REF and project/region/service. Read service JSON first. If candidate outputs were lost, resolve the candidate tag, then verify its revision's status.imageDigest matches EXPECTED_IMAGE before any mutation. If ambiguous, print the specific status and stop for maintainer review. If PREVIOUS exists and the failed candidate alone now has 100%, restore --to-revisions="$PREVIOUS=100" with gcloud run services update-traffic, re-read the service and verify. If PREVIOUS already receives 100%, leave routing untouched. If neither is true, report observed split; do not guess. Remove a failed candidate tag with --remove-tags=candidate only if it still designates the verified failed revision and it is not PREVIOUS. If first deployment failed with no prior version, report failed bootstrap, withhold caller handoff and have the owner re-enable the Invoker IAM check on alai-staging and confirm anonymous requests are rejected until fixed. Leave the workflow red. For ambiguous provider timeout never auto-repeat the paid POST. Manual rollback of a successful release uses the saved previous revision name and same traffic command; preserve registry images and secret versions needed by that revision.
Example — Invalid Groq key on a second revision → old default stays live. Failed stable smoke after switch → restore verified PREVIOUS.
Check — Root: bash -n ALAI/ci/recover.sh && actionlint .github/workflows/alai.yml. Exercise on synthetic service-state fixtures: previous=100, candidate=100, unknown split, first deploy. Perform a staging rollback rehearsal when two retained revisions exist.
Finish — Stop. Return the scoped patch or evidence, actual result (PASS / FAIL / NOT RUN), and any missing input.
~~~~

## Caller acceptance · hand these cards to each component owner

### I01 · Make the staging ALCore client call ALAI

Copy this card by itself.

~~~~text
I01 / outcome — Make the staging ALCore client call ALAI.
Ready when — D04b stable service URL and staging ALCore service identified by G01.
Read / reuse — ALCore/app/ai_client.py reads AI_SERVICE_URL and appends /api/v1/ai/assess or /api/v1/ai/underwrite. ALCore/app/main.py underwrite_mortgage_application enforces role and lifecycle.
Write — Operator update to staging ALCore environment only; existing Python client is reused.
Change — Set AI_SERVICE_URL to the stable https://…run.app origin with no trailing slash or /api suffix. Through the existing Core deploy configuration preserve this setting on subsequent deploys. For a one-time Cloud Run config update use gcloud run services update "$CORE_STAGING_SERVICE" --project="$PROJECT" --region="$CORE_REGION" --update-env-vars="AI_SERVICE_URL=$ALAI_URL". Confirm service identity before the update. Use a seeded synthetic APPLIED application with valuation, signed in as a staging underwriter. Trigger the normal Core application action once. It must reach ALAI and persist via Core. The 200 s Core client timeout should exceed the 180 s crew wait; measure cold-start time in staging.
Example — For https://alai-host.run.app the emitted URL ends in /api/v1/ai/underwrite exactly once. Missing role or invalid state must still be rejected by Core.
Check — Run ALCore/tests/test_ai_underwriting.py in the Core project’s test environment. Live: one eligible synthetic application reaches AI_DELIBERATED through Core. Record IDs for synthetic data only; no borrower details or tokens.
Finish — Stop. Return the scoped patch or evidence, actual result (PASS / FAIL / NOT RUN), and any missing input.
~~~~

### I02 · Verify direct ALAI access from the ALWeb staging origin

Copy this card by itself.

~~~~text
I02 / outcome — Verify direct ALAI access from the ALWeb staging origin.
Ready when — D04b URL and G02 HTTPS origin. Reuse the real browser hosting environment.
Read / reuse — ALWeb/AL-Web-React-Dashboard/.env.example and src/services/api.ts currently use VITE_API_BASE_URL for authenticated Core requests.
Write — M ALWeb/AL-Web-React-Dashboard/.env.example; staging frontend build environment; no screen changes.
Change — Add VITE_ALAI_BASE_URL= to the example. Set the real build environment variable to the returned ALAI origin, rebuild the staging Web asset bundle when a direct feature consumes it. Keep VITE_API_BASE_URL for ALCore. From the deployed ALWeb page in browser devtools, substitute the real ALAI origin and run the call below; this is a staging acceptance probe and does not require a new end-user feature:
await fetch(ALAI_ORIGIN + "/api/v1/ml/predict/rf", {method:"POST", headers:{"Content-Type":"application/json"}, body:JSON.stringify({county:"Dublin",floor_area:110,bedrooms:3,bathrooms:2,year_built:2005,property_type:"DETACHED",ber_rating:"B2"})}).then(r=>r.json())
Use the same origin as the new setting; do not attach Core authorization or provider keys. Observe OPTIONS and POST in Network. A request from curl alone does not exercise browser CORS.
Example — ALWeb gets {model:"rf", prediction:<positive number>}. Core sign-in still targets Core.
Check — Browser on deployed origin: verify preflight allows that exact origin, POST is 200 and JavaScript can read the response. Record actual staging browser origin and route.
Finish — Stop. Return the scoped patch or evidence, actual result (PASS / FAIL / NOT RUN), and any missing input.
~~~~

### I03 · Verify direct Android access to the staging ALAI host

Copy this card by itself.

~~~~text
I03 / outcome — Verify direct Android access to the staging ALAI host.
Ready when — D04b URL; Android debug build setup and emulator or device.
Read / reuse — ALMobile/app/build.gradle.kts reads apiBaseUrl for Core; NetworkModule.kt supplies authenticated Core Retrofit; src/androidTest contains device tests.
Write — M ALMobile/app/build.gradle.kts; C ALMobile/app/src/androidTest/java/com/mortgee/al_mobile/AlaiStagingHealthTest.kt.
Change — Expose a separate debug build config string ALAI_BASE_URL from Gradle property alaiBaseUrl, empty by default. Validate a provided URL with the existing HTTPS/no-userinfo/no-query/no-fragment/trailing-slash conventions; leave the Core base URL and interceptor alone. Add a device acceptance test named AlaiStagingHealthTest: skip explicitly when the setting is empty; otherwise issue a real OkHttp GET to the configured origin + api/v1/health, using a separate client, 120 s call timeout, no Core token, close response, assert status 200 and JSON status ok. Use fully qualified test class com.mortgee.al_mobile.AlaiStagingHealthTest. This exercises Android transport without adding an app screen. Feature clients may subsequently read the same setting.
Example — A staging Android build configured with a trailing-slash service origin reaches ALAI while private app requests still use ALCore.
Check — From ALMobile/: sh ./gradlew :app:connectedDebugAndroidTest -PalaiBaseUrl="$ALAI_URL/" -Pandroid.testInstrumentationRunnerArguments.class=com.mortgee.al_mobile.AlaiStagingHealthTest. Confirm one actual PASS, not an assumption skip. Android SDK, Firebase debug config and emulator/device are required.
Finish — Stop. Return the scoped patch or evidence, actual result (PASS / FAIL / NOT RUN), and any missing input.
~~~~

## Acceptance and recovery record

| Requirement | Evidence to keep in the PR or deployment summary |
|---|---|
| Push produces two downloadable artifacts | C02–C03. Link one successful working-branch run and show both IDs and the skipped deploy. |
| Local models can be upgraded independently | M01–M03. Demonstrate a hash mismatch fails. For v2, publish two assets, update the selected tag and hashes in a PR, and merge after tests. |
| Main deploys exactly the selected API and models | C04–D04b. Record merged commit, GitHub artifact IDs, approved tag, Google image digest and serving revision. |
| The container serves requests on Google's port | P02–P03 and C05. Use port 9090 locally to catch a hardcoded 8080, then check public HTTPS without a port suffix. |
| Groq supplies the complete underwriting crew | A01 and A05, deterministic endpoint test, then one successful D03 result with structured valuation and a decision. |
| All three callers have access | I01 Core persisted synthetic result, I02 browser preflight plus prediction, I03 device-originated request. A laptop curl alone does not close these cards. |
| Failure cannot silently ship the wrong model | M03/C04 checksum failure, D03 provider failure, D04b/D04c traffic confirmation/rollback; record a known-good revision. |
| Staging stays within the intended deployment scope | No release/prod deployment job, Kubernetes cluster or hosted training schedule. Keep the active and last good registry digests available for recovery; prune old Actions artifacts on their short retention. |

**When to stop a worker.** Missing approved release assets blocks M02/M03 and their downstream runs, not edits to the Docker recipe, Groq selector or CORS. Missing Groq credentials blocks live underwriting, not the mocked test suite. A missing cloud resource ID belongs to G01/G02, never to a guessed constant. When a deterministic test breaks on an unmodified baseline, reproduce it with the same artifact pair and dependencies, report the exact failed assertion, and give the maintainer a separate focused fix card. Do not make a failing gate pass by deselecting it.

**Implementation and verification boundary.** This is a planning deliverable. No model was trained or uploaded, no cloud resource or caller configuration was changed, and no provider was invoked. The author checked repository paths, exercised the API archive layout against the attached source in a scratch Git repository, and syntax-checked the candidate/traffic shell excerpts. These checks used no external services. Agent and live acceptance results must be filled in during implementation.

## References

- [Inspected monorepo revision](https://github.com/mortgee-group/agentic_lender/tree/1114a619c5723bea0660568e40736de47fa72b71) and [existing mobile delivery pipeline](https://github.com/mortgee-group/agentic_lender/blob/1114a619c5723bea0660568e40736de47fa72b71/.github/workflows/mobile.yml).
- [GitHub Release creation](https://cli.github.com/manual/gh_release_create), [artifact upload](https://github.com/actions/upload-artifact), [artifact ID download](https://github.com/actions/download-artifact), [WIF authentication action](https://github.com/google-github-actions/auth).
- [Model persistence and compatible dependency versions](https://scikit-learn.org/stable/model_persistence.html).
- [Deploy a Cloud Run service](https://docs.cloud.google.com/sdk/gcloud/reference/run/deploy), [container registry pushes](https://docs.cloud.google.com/artifact-registry/docs/docker/pushing-and-pulling), [public access](https://docs.cloud.google.com/run/docs/authenticating/public), [Secret Manager integration](https://docs.cloud.google.com/run/docs/configuring/services/secrets), [traffic migration and rollback](https://docs.cloud.google.com/run/docs/rollouts-rollbacks-traffic-migration).
- [Groq model](https://console.groq.com/docs/model/openai/gpt-oss-120b) and [provider rate limits](https://console.groq.com/docs/rate-limits).
