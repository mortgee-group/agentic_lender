# AL-Web final acceptance test guide

Use the merged submission revision, fictional accounts and a designated development environment. This is a **test plan**, not a claim that the full integrated system has passed.

## Record the environment

| Field | Record at test time |
|---|---|
| Date/time, tester | |
| Git commit (git rev-parse HEAD) | |
| AL-Web build / hosting origin | |
| AL-Core revision / API base URL | |
| AL-AI version / model and LLM availability | |
| Firebase project (no credentials) | |
| Blockchain network / contract (no private keys) | |

## Build and automated regression

From ALWeb/AL-Web-React-Dashboard, with .env.local configured:

```bash
git rev-parse HEAD
node --version
npm ci
node --experimental-strip-types --test "tests/*.test.mjs"
npm run build
npm run dev
```

The 31 focused logic tests passed against the earlier documentation branch base in an isolated Node 24 run on 19 December 2026. Staff invitation tests extend this suite; rerun all focused tests on the final revision. They exercise synthetic data; this does not establish a successful production build or live backend, blockchain or Android integration. Rerun on the merged submission commit and record terminal output and exit codes.

| Check | Expected | Actual / result |
|---|---|---|
| npm ci | Dependency install exits 0 | Not run |
| Node focused tests | All suites pass | Rerun on final commit |
| npm run build | TypeScript + Vite succeed, dist/ created | Not run |
| Local browser startup | Login loads, no blocking console errors | Not run |

## Live workflow

Use at least two fresh fictional applications: one approved/funded/closed and one rejected. Keep at least one active application available for stress testing. Ask the team administrator to ensure a valid broker assignment and that the staff profiles and services are deployed.

| ID | Action / role | Expected result | Actual / evidence |
|---|---|---|---|
| A01 | Register new borrower; sign out and in, refresh | Profile has borrower role; no invitation required; same UID and workspace | |
| A02 | Authenticate missing-profile test identity and try normal login | Access refused; explicit Complete signup available for all roles; staff require invitation | |
| A03 | Authenticated developer test: submit broker/underwriter role without a valid invitation to POST /users/me with a fresh fictional identity | HTTP 403, no staff profile written; existing valid staff accounts still sign in | |
| A03a | Register broker and underwriter with role-specific valid invitations | Correct verified role and UID; existing profiles remain unchanged | |
| A03b | Use wrong-role/invalid invitation then complete signup with correct invitation | No access or profile until AL-Core accepts the invitation; recovery uses the same UID | |
| A04 | Sign in as each of borrower, broker and underwriter and open API connection status | Matching UID and role, authorised dashboard; unauthorised routes fail/hidden | |
| A05 | Borrower submits complete mortgage | APPLIED and saved ID; borrower can reopen their application | |
| A06 | Assigned broker opens same record; unrelated broker attempts access | Assigned broker can view/assess; unrelated broker cannot | |
| A06a | Check an unpaid application; complete and verify Android sandbox payment; refresh | Assessment disabled before payment, enabled only after verified PAID; fee and timestamp displayed | |
| A07 | Run property assessment and reopen collateral dossier | Saved RF valuation and metrics; no rerun on dossier read; legacy missing metrics marked unavailable | |
| A08 | Underwriter runs AI underwriting, opens AI Audit | AI_DELIBERATED; saved result, memo and agent trail survive refresh | |
| A09 | Inspect decision before AI review and then approve with confirmations | No approval until genuine AI evidence and explicit review/rate confirmation; UNDERWRITER_APPROVED after success | |
| A10 | Check tokenization and run audit verification | Matching completed token, chain ID, transaction, audit hash, VERIFIED checks on designated chain; capture actual outcome | |
| A11 | Confirm simulated funding then closure; refresh pipeline | FUNDED then CLOSED, timestamps and actors persisted; actions cannot repeat | |
| A12 | Reject separate AI-deliberated application | CLOSED with REJECTED decision; no mint/funding action | |
| A13 | Export individual application PDF and CSV and portfolio CSV | Files open; data and lifecycle match record; missing evidence labelled; no write requests | |
| A14 | Underwriter runs zero shock, +100/+200/+300 bps and downturn scenarios | Portfolio results and chart agree with rows; funded/closed excluded; no mutations | |
| A15 | Mobile borrower sends message to assigned broker and receives Web reply | Same authorised conversation; no unrelated participant access | |
| A16 | Mobile borrower messages deciding underwriter after human decision | Deciding underwriter can reply; non-deciding underwriter denied | |
| A17 | Reload & logout; repeat access checks for other roles | Saved data persists, logged-out user has no authenticated portal access | |

## Negative and regression checks

| ID | Action | Expected result | Actual / evidence |
|---|---|---|---|
| N01 | Borrower/unassigned broker requests another application | HTTP 403 and no disclosure | |
| N02 | Load missing or legacy assessment/AI evidence | Unavailable state; no fabricated data or human approval without evidence | |
| N03 | AL-AI or AL-Core unavailable (coordinated test environment) | Clear error; no speculative success | |
| N04 | Missing, pending or mismatched blockchain record | Verification status accurately shown; funding blocked; retry recovery only when eligible | |
| N05 | Reopen completed funding/closure action | No duplicate lifecycle mutation; stale or conflicting state refreshes | |
| N06 | Older chat history (more than 30 messages) | Cursor pagination, chronological order, no duplicate message IDs | |
| N07 | Ambiguous send due to network interruption | Draft retained; explicit refresh/review before any manual resend | |
| N08 | Empty portfolio and invalid scenario parameters | Clear empty/validation state, no fabricated results | |
| N09 | Export long credit memo or formula-like test text | PDF pages readable; CSV formula safety and aligned data | |

Record PASS, FAIL, BLOCKED or NOT RUN, plus evidence and issue references. Never change deployment infrastructure or induce failures against another user's data. If a test cannot be run, record the blocker rather than marking it passed.

## Submission evidence

Save screenshots/terminal output from the actual run: three role dashboards, application ID and lifecycle, persisted dossier and AI findings, confirmed token metadata and verification result, funding/closure, report files, stress chart and two-way messages. Use fictional data and do not include passwords, tokens, private keys or personal information. Record the final Git commit and any known limitations in the assignment. If necessary, coordinate with team owners for AL-AI, Firebase and Anvil before testing.
