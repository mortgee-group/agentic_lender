# Agentic Lender — AL-Web

React + TypeScript + Vite portal for **borrowers, mortgage brokers and bank underwriters**, matching the GroupProject-Year3-2026 specification.

## Current authentication and registration

AL-Web uses Firebase email/password authentication and trusted AL-Core Firestore user profiles. The interface derives its role from GET /users/me after confirming the profile UID matches the signed-in Firebase UID. Public registration creates borrower accounts only. Broker and underwriter accounts require authorised provisioning. Existing staff profiles keep their current role. No demo-email mapping, localStorage role fallback, or staff self-provisioning remains in the active portal.

See [Manual staff account provisioning](../../ALCore/docs/STAFF_ACCOUNT_PROVISIONING.md) for administrator setup and access tests. If the Firebase borrower account was created but the profile request failed, sign in through **Complete borrower signup** using the same account. Do not use this recovery flow for a staff account; contact an administrator.

## Run locally

Install Node.js 24.12.0+ (or Node.js 26), then from this folder:

```bash
npm ci
npm run build
npm run dev
```

Open http://localhost:5173. Copy `.env.example` to ignored `.env.local` and configure the shared Firebase Web SDK project. Enable Email/Password sign-in in Firebase Authentication. Set `VITE_API_BASE_URL` to the authorised AL-Core development service, or to http://127.0.0.1:8000 when running AL-Core locally. Restart Vite after editing environment variables. Do not commit credentials or tokens.

Use provisioned fictional accounts for all three roles. Sign in, refresh, sign out, and verify role-specific dashboards and **API connection status**. The diagnostics can read profile and permission state but cannot create or change profiles.

The following sections record earlier development milestones; their historical sample-data and integration limitations do not describe the current portal. Earlier stage testing guides are historical. The registration instructions above supersede all earlier demo registration and role-selection instructions.

## Live mortgage application retrieval (read-only)

On the Dashboard, Loan Files and Pipeline pages, **Live mortgage applications**
calls `GET /applications` with the signed-in Firebase ID token. This is a
separate panel above the existing fictional sample dashboard. It never
substitutes sample data when the API returns an empty list.

AL-Core filters applications according to the **verified backend Firestore
profile**, not the UI-only selected role. Borrowers only receive their own
applications, brokers receive applications whose `brokerId` matches their UID,
and underwriters receive all accessible applications.

Click **Refresh** to re-fetch. Missing application records appear as a genuine
empty state; API errors including HTTP 403 are displayed instead of showing
synthetic records. A missing `riskTier` or `approvalLikelihood` is displayed
as **Not assessed**. The backend's Tier 1 (lowest risk) through Tier 5
(highest risk) nomenclature is retained.

The existing fictional pipeline and detail views are not yet wired to the
real application IDs. The next step is `GET /applications/{applicationId}`,
then Borrower `POST /applications`; do not open a demo file using a real ID.

## Borrower mortgage application submission (development-only)

The Borrower navigation now includes **New Application**. Its form matches
`POST /applications` in current `ALCore/app/models.py`: numeric income,
liabilities, deposit, term, asking price, county, floor area, bedroom and
bathroom count, year built, property type, and BER rating.

The user must have a verified Borrower profile in AL-Core. The API uses their
verified Firebase UID as `borrowerId`, calculates requested loan amount and
estimated LTV, and persists a real Firestore application. The frontend does
not submit borrowerId or allow brokers or underwriters to create applications.

**Use fictional test information only.** A successful submission shows the
new document ID and refreshes the Live Applications panel in My Applications.
The sample application tables remain separate and fictional. Sign in as the
Underwriter to confirm the new application is visible through their API
access. The Broker should not see the unassigned application (`brokerId=null`).

## Live application details — GET /applications/{applicationId}

Each row in the **Live mortgage applications** panel has **View details**.
This opens a dedicated read-only page and requests the selected Firestore
application from AL-Core using the current Firebase ID token. The API itself
checks the verified role and record ownership; the client cannot bypass that
by changing its demo role. A 403 or 404 is shown explicitly. The **Back**
button returns to the Dashboard, My Applications or Pipeline page where the
live record was opened.

The details page presents the application's status, assessment, finance,
property, assigned borrower UID and optional broker UID. Not-yet-assessed
fields are clearly marked. It is separate from the pre-existing fictional
Loan File Details page. No AI actions or updates are performed by viewing.

## Live API dashboards and PR preparation

The Borrower, Broker and Underwriter Dashboard, Pipeline and My Applications
screens now use the authenticated `GET /applications` response, without
showing fictional summary metrics or pipelines. All displayed totals, pending
counts, high-risk counts and assessed counts are calculated from the user's
AL-Core-permitted records. Empty responses remain empty.

A dedicated **API connection status** link in the sidebar footer exposes
the Firebase token, Firestore profile and backend role diagnostic panel.
These diagnostics are removed from normal dashboard and application pages.

Synthetic AI Audit examples and their fictional supporting file view remain
available for development but are clearly labelled `SAMPLE DATA`. The
header labels normal workspaces `LIVE AL-CORE`.

The branch currently changes only
`ALWeb/AL-Web-React-Dashboard/`. Before creating a PR, update it from
`main`, run `npm ci`, `npm run build`, verify borrower/broker/underwriter
workflows, and review development-only client-selected role provisioning.

## AI integration stage 1 (feature/web-ai-integration)

The live mortgage application detail page now offers explicit, confirmed
AI operations backed by AL-Core:
- **Run property assessment** is available for Broker and Underwriter roles
  (`POST /applications/{id}/assess`). Broker access additionally requires
  backend assignment to the particular application. This saves a valuation
  to the shared Firestore project.
- **Run AI underwriting** is visible only to Underwriter role
  (`POST /applications/{id}/underwrite`). It saves an AI decision and updates
  the application lifecycle. It may take considerably longer than valuation.

These actions do not fire automatically. Results and backend errors appear
inline. Only fictional development test records may be used. An AI
recommendation is not a final lending approval. The underlying services must
be deployed and configured; HTTP 502/503 may indicate AL-Core cannot reach
AL-AI, not a React bug.

Initial AI results are displayed as returned. A persistent structured audit
view and workflow status transitions remain future milestones. All changes
are confined to AL-Web.

## AI response presentation (offline development)

The live application detail page now includes **Preview example results
(offline)** for Brokers and Underwriters. This toggles the same structured
`AiResults` component used for real `POST /assess` and `POST /underwrite`
responses; no API call is made and no Firestore document is written.

Example response data is explicitly labelled **EXAMPLE DATA — NO AI
INFERENCE** and does not represent the opened mortgage application or real
market conditions. The component renders: ML valuation and affordability,
AI recommendation, risk tiers, conditions, model-specific agent output,
raw trail, and credit memorandum. Actual service results, when available,
have a separate **AL-CORE API RESPONSE** label.

The API currently provides these results directly after executing the
POST operations. Persistent historical decision retrieval will require an
authorised read endpoint in AL-Core; reloading the page does not restore
the full detailed decision trail.

## Standalone Macro Stress Testing (Underwriter)

The Underwriter's Stress Testing navigation now opens a local scenario calculator instead of a placeholder. It starts with **fictional** figures. An Underwriter can edit principal, explicitly assumed property valuation, gross annual income, existing **annual debt service**, repayment term and interest rate; apply a 0–500 bps rate increase and 0–50% property downturn; and compare repayment, DTI, LTV and risk score before and after the shock.

The calculation mirrors the arithmetic and thresholds in `ALAI/app/stress_test.py` (reviewed 21 November 2026): fully amortising monthly repayments, annual debt service / gross income DTI, risk score increments at DTI >35/45% and LTV >80/90%, UNAffORDABLE if stressed DTI >50% or LTV >100%, MARGINAL if DTI >40% or LTV >90%. **Critical difference:** AL-AI uses an RF ML prediction as the original property value. This Web feature instead uses a user-supplied property value; its results cannot be described as ML-backed or equivalent to AL-AI outputs.

The page makes no AL-Core/AL-AI requests, persists nothing and cannot change a loan application or issue a lending decision. Full integrated portfolio stress testing remains a separate dependency.

Manual tests: reset to defaults; compare zero shock vs +100/200/300 bps; test a 10–30% decline; verify LTV and repayments increase as expected; test zero interest and zero existing debt; reject invalid loan/term/income and confirm previous results remain unchanged; verify only Underwriter navigation exposes the page, and that other application routes remain functional.

### Selecting a live application for a stress scenario

Underwriters can populate the local stress simulator from an application returned by authenticated `GET /applications`. Select a live application using its ID, county and status, or choose the fictional example. The app maps requestedLoanAmount (falling back to asking price minus deposit), householdAnnualGrossIncome, existingDebtLiabilities, requestedMortgageTerm and sellerAskingPrice to the simulator inputs. **The asking price is a property-value assumption, not the ML valuation.** The application's contractual interest rate is not returned by AL-Core; the simulator therefore keeps an editable assumed rate. The UI explicitly identifies the application used for the displayed results and requires clicking Run local stress test after loading or changing inputs. Refresh applications is read-only. No results are persisted and no backend modifications are required. An API failure leaves the fictional example available.

### Portfolio-wide stress testing and graphical comparisons

Underwriters can now select **Entire active portfolio** on the Stress Testing page. This uses authenticated `GET /applications` and evaluates all accessible records in `APPLIED`, `AI_DELIBERATED`, or `UNDERWRITER_APPROVED` (not `FUNDED` or `CLOSED`). The common interest-rate assumption and scenario shocks are applied independently to each active application using the same local calculator as single-mortgage mode. Incomplete/invalid records are skipped and counted rather than silently treated as affordable. A summary shows the number tested, unaffordable loans and LTV breaches, while a paired bar chart compares original and stressed risk tier counts. A detail table lists each tested mortgage. No network calls beyond reading authorised applications, AI execution, backend mutations or persistence are involved. The seller asking price is a value proxy; actual interest rates and ML valuations are not retrieved from AL-Core.

Manual test: use an Underwriter with multiple active applications; test +100/+200/+300 bps and 10/20/30% property declines, verify original/stressed tier counts both total the number tested, confirm counts correspond to the detail table, verify invalid records are skipped, and confirm funded/closed records do not contribute. Check empty list, backend error, switching modes, and single-mortgage regression.

## Human Underwriter decision and role-specific AI workflow

- Broker: use **Run property assessment** on assigned live applications in APPLIED status (POST /applications/{id}/assess).
- Underwriter: use **Run AI underwriting** on APPLIED applications (POST /applications/{id}/underwrite). AL-Core PR #27, if merged and deployed, requires a saved valuation first. No fake assumption is made that valuation has completed.
- Underwriter: once the application is AI_DELIBERATED, choose **Approve mortgage** or **Reject mortgage**, explicitly acknowledge the action and submit PATCH /applications/{id}/decision with {decision: APPROVED|REJECTED}. The backend authorises the user's role and enforces the lifecycle precondition.
- Successful approval records UNDERWRITER_APPROVED; rejection records CLOSED with underwriterDecision REJECTED. Application detail shows the recorded decision, deciding UID and time after refresh. A rejected application must not be presented as merely a generic closed approval.
- This UI only issues real API operations after explicit user action and confirmation. It does not fabricate approval, and cannot override completed decisions. Errors, including concurrent decision conflicts (HTTP 409), are shown without claiming success.

Manual testing: broker assessment for assigned application; underwriter AI underwriting after valuation; ensure an APPLIED application cannot receive a human decision; confirm approved/rejected outcomes on separate fictional applications; refresh and confirm decisions persist; verify broker/borrower never see human decision controls; verify duplicate attempts produce safe errors. The deployed backend and AL-AI must be available for full end-to-end testing.


### PR #28 review follow-up: human decision gated on AI review

Nikoll requested that an Underwriter explicitly trigger `POST /applications/{id}/underwrite`, see the real AI recommendation and reasoning, and only then use `PATCH /applications/{id}/decision`. The existing `AiActions` already provided a confirmed **Run AI underwriting** action available at `APPLIED` for Underwriters; this follow-up retains its real `UnderwritingResponse` in the parent Live Application Details component so an AL-Core record refresh does not discard the recommendation, credit memo, conditions, and agent results. The final human decision form is disabled until a matching real AI response is available to review (the fictional preview cannot unlock it). Backend role, valuation prerequisite, lifecycle state, and decision authorisation continue to be enforced by AL-Core.

**Known backend dependency:** AL-Core currently saves AI decisions but does not expose a GET route for the saved full AI decision response. After a browser reload or opening an already `AI_DELIBERATED` application, the detailed saved response cannot be retrieved; accordingly the frontend deliberately keeps human approval/rejection disabled rather than falsely claiming the AI has been reviewed. Nikoll plans to add a read endpoint; once it lands, retrieve the saved evidence for already-deliberated applications and enable the review workflow without rerunning underwriting. The assessment/underwrite routes are POST actions with side effects and must not be used as GET substitutes.


### Saved AI decision retrieval (PR #33)

On reopening an Underwriter application in `AI_DELIBERATED` or a later state, AL-Web now performs authenticated read-only `GET /applications/{id}/ai-decision` using the endpoint merged in AL-Core PR #33. The persisted response is rendered in the existing AI findings, agent trail and credit memo component. The approval/rejection form is enabled only for `AI_DELIBERATED` applications when an authentic, matching AI response with a recommendation and credit memo is loaded. HTTP 404 displays a missing-evidence message; 403 and other errors are shown, with a retry control. No POST request is used to retrieve stored decisions. Note that merging PR #33 is not itself proof the hosted Cloud Run deployment has the updated route; deploy AL-Core before live testing.

Test: Underwriter opens an already AI_DELIBERATED application, refreshes browser, confirms saved AI results and human decision controls; verify APPLIED does not request stored AI evidence, and missing/403/failed GET does not allow a decision without genuine prior POST evidence. Verify Broker/Borrower cannot query the saved AI decision via this UI. After a successful POST underwriting, the result remains visible while the application record refreshes.

## Live loan origination pipeline

Open Assigned Pipeline (Broker) or Loan Pipeline (Underwriter). The pipeline uses authenticated GET /applications, not the Sprint 1 sample dataset. Stage counts and portfolio totals describe all accessible records. Search application IDs, borrower/broker UIDs, county or property type; filter by lifecycle, risk tier, approval likelihood and LTV; sort by date, requested amount or LTV. Missing risk/likelihood values remain unassessed and missing numeric values sort last. Clicking a stage filters the table. View details opens the existing authorised live application detail page. Refresh fetches current records. This is a read-only frontend feature; approval and settlement transitions still require backend implementation. No new dependencies or AL-Core changes are required.

Manual verification: sign in as broker and underwriter; check portfolio counts against GET /applications; test combined filters, reset, all five stage buttons, null values, sorting and empty results; open a record and return to the pipeline; verify Borrower dashboard and My Applications remain unchanged. Test HTTP errors and an account with no assigned applications.


## Live collateral assessment dossier

Broker and Underwriter users can open **Collateral dossier** from an authorised AL-Core application in the live application list. The new `CollateralAssessment.tsx` fetches `GET /applications/{id}` and displays financial, property, assignment and risk summary fields. It computes *indicative asking-price LTV* and deposit percentage only from submitted values, explicitly distinguishing them from the stored estimated LTV. The current read API does not return the ML valuation amount or a complete DTI breakdown, so the comparison and DTI are marked **Not available**, not fabricated. A link returns the user to the existing live application workflow (AI and human approval remain independent). No calls to `/assess` or `/underwrite` are issued when opening the dossier; it is read-only.

Test with both Broker and Underwriter accounts; verify access to authorised applications only, 403/404 handling, refreshing records, unknown valuation and null risk values, and that Borrower users do not see the collateral link. Check navigation back to applications and into live details.

## Underwriter decision reports and exports

The Underwriter's **Settlement & Export** menu now opens a **Decision Reports & Exports** page, without performing settlement. It downloads a portfolio CSV using authenticated `GET /applications` and an individual PDF by re-fetching `GET /applications/{id}`. All data comes from AL-Core, not the fictional UI dataset. The exported PDF includes financial/property fields and any returned `underwriterDecision`, `decidedBy` and `decidedAt`. If no decision exists it says so and never infers approval or rejection from CLOSED status. Historical AI audit trails/credit memorandum, ML valuation value and blockchain receipt are explicitly marked unavailable because the required read endpoints are absent. The PDF is generated using a small, dependency-free browser PDF writer with ASCII transliteration for unsupported characters; the CSV uses formula-injection protection for spreadsheet readers. Nothing is persisted or transmitted beyond the existing authenticated GET requests.

Test: login as Underwriter; verify loading and empty/error states; download CSV and check IDs, column alignment and formula safety; select an application and download PDF, check validity and field values; confirm decision fields for both approved and rejected test records, and no invented AI/chain data. Verify no settlement or write action occurs. Both export formats contain sensitive financial/identity values and should not be shared outside the development team.


## AL-Core PR #35 mortgage approval compatibility

Approving now requires `confirmInterestRate: true` on authenticated `PATCH /applications/{id}/decision`. AL-Web shows the backend's fixed **4.00% development rate (400 basis points)** and an opt-in interest-rate confirmation checkbox only for approval. Both this checkbox and the pre-existing AI-review confirmation must be checked. Rejection sends `confirmInterestRate:false` and requires no rate confirmation. The backend rate is mirrored in the frontend because no product-rate read endpoint is available; this is not a calculated APRC or personalised offer. Approved amount, stored product rate, and confirmed state are displayed from `GET /applications/{id}` when returned. This change does not call blockchain tokenization.

Manual regression tests: reopen an `AI_DELIBERATED` application with saved AI evidence; approval must be disabled until both review and rate confirmation are selected; inspect PATCH body for `{"decision":"APPROVED","confirmInterestRate":true}`; check backend decision persists. Rejection must not require the rate checkbox and sends `confirmInterestRate:false`. Validate missing AI evidence, backend HTTP 422/409, and legacy loan records with absent approved fields. Confirm the updated AL-Core version is deployed before live testing.


## Live dedicated AI Audit Console

The Underwriter's AI Audit navigation now reads authorised applications from `GET /applications` and persisted evidence from `GET /applications/{id}/ai-decision`. It reuses the structured AI result viewer for recommendation, rationale, conditions, agent outputs, raw deliberation trail and credit memo. The stored human decision is shown separately. A separately supplied consensus record is displayed if present; AL-AI currently returns recommendation and agent outputs rather than a dedicated vote record. No consensus is fabricated.

The console does not use sample applications or rerun underwriting, and Broker/Borrower navigation cannot open it; the server's existing Underwriter-only evidence permission remains authoritative. The live application detail has a link to the matching audit. This change is AL-Web only.

Manual checks: sign in as Underwriter, select an AI_DELIBERATED or later application, verify the returned ID, decision, memo and agent findings, switch records quickly, refresh, open the live file and return. Test APPLIED, empty list, missing evidence, missing optional fields, mismatched response, HTTP 401/403/404 and failed requests. Verify no POST or PATCH calls, no synthetic fallback, and no audit navigation for Broker/Borrower. Run `npm ci && npm run build` and `node --experimental-strip-types --test tests/auditEvidence.test.mjs` from the web project.
