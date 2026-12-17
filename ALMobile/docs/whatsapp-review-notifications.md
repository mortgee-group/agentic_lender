# Android review notices on WhatsApp

## Which PRs qualify?

The notifier scans open, non-draft PRs from `mortgee-group/agentic_lender` into
its own `main`. The changed files must include a path under `ALMobile/`.
Any change under `.github/`, including an old rename path, disqualifies the
PR. A PR editing these checks or other CI wiring cannot receive a notice,
even if it also changes Android files.

The newest associated `Mobile CI and delivery` pull request run (workflow
`387275511`, `.github/workflows/mobile.yml`) must have succeeded on the
**exact current PR head SHA**. Its current attempt must contain exactly one
successful `Secret scan` and one successful `Android checks`. An older green
attempt, a synthetic merge SHA or incomplete evidence cannot qualify.

PR creation must fall between the later of activation and 24 hours ago
and the current time, inclusive. Updating a PR or rerunning CI does not
reset creation time. Never move the cutoff backward to replay notices.
**No backfill for #49**, which appears in synthetic tests.

A successful same-repository Mobile PR completion can start a scan.
The fallback runs at minutes 13 and 43 UTC each hour. Allow about 30 minutes
plus scheduler and provider delays. Each scan handles at most one PR,
starting with the lowest eligible unreserved number. Delays can push a PR
outside the window.

## Trust and configuration

`WhatsApp PR notification` (`.github/workflows/whatsapp-pr.yml`, workflow
`417802421`) runs trusted default-branch code only. Never check out or
execute PR or fork code in that privileged workflow. Its GitHub token has
only `contents: read`, `actions: read` and `pull-requests: read`. Reservation
uploads use the Actions artifact service. Only the final step receives
the existing WAHA secrets.

The following repository variables describe an authorized deployment.
Leave settings untouched during an audit.

| Variable | Required value |
| --- | --- |
| `WHATSAPP_ANDROID_NOTIFY_ENABLED` | Exactly `true` (lowercase) to enable. Leave unset for an inactive deployment. |
| `WHATSAPP_ANDROID_NOTIFY_ACTIVATION_UTC` | Approved UTC start in `YYYY-MM-DDTHH:MM:SSZ`, whole seconds, no later than scan time. |
| `WHATSAPP_ANDROID_NOTIFY_RETENTION_DAYS` | `7` for the seven-day guarantee. A higher integer is accepted but the upload still requests seven days. This assertion cannot change retention policy. |

The existing secrets are `WAHA_URL` (HTTPS origin with lowercase DNS host,
optional non-default port and optional trailing slash), `WAHA_API_KEY`
(`X-Api-Key` header) and `WHATSAPP_GROUP_ID` (numeric group ID ending in
`@g.us`, optionally two numeric parts joined by a hyphen). The notifier uses
session `default` and `POST /api/sendText` with the PR number and canonical
link. No title or body is forwarded.

## One attempt per PR

The serialized notifier reserves `android-review-pr-<number>` across heads
and attempts before delivery. It confirms the uploaded artifact ID, origin
and retention, then rechecks eligibility and the reserved head. A reservation
can remain even if the send never starts. Neither a reservation nor a green
workflow proves receipt.

This relies on trusted historical notifier runs on main, immutable artifacts
retained for seven days without early deletion, and complete Actions metadata
visibility. Inconsistent observations block sending. Repeated reads cannot
detect every silent deletion or eventual-consistency gap. Two empty reads
can miss a reservation. The ledger cannot guarantee exactly-once delivery.

**Never retry the workflow on an uncertain response**, including a timeout.
Preserve the reservation. Record the PR, head, run and artifact IDs and UTC
times. Only reconcile manually after authoritative evidence of non-delivery
and separate approval. Missing metadata or a failed run is insufficient.

## Read-only dry run

1. Review the local notifier workflow and the four implementation scripts in
   `.github/scripts/`. Trace the default-branch checkout, gates, selection,
   reservation and final recheck. Do not invoke the live adapter, even in
   `check` mode.
2. Review the four test modules and `.github/workflows/whatsapp-notifier-checks.yml`.
   This separate `pull_request` check can execute untrusted PR tests with
   `contents: read`, no persisted checkout credentials and an empty test
   environment. Its name is outside the notifier's `workflow_run` filter.
   From the repository root on an offline machine, run the reviewed mocks.

   ```bash
   /usr/bin/env -i /usr/bin/python3 -B -E -S -m unittest discover -s .github/scripts
   ```

   Confirm the suite reports `OK`. The fixtures simulate GitHub and WAHA,
   including stale heads, reservations and ambiguous responses. Hosted checks
   require a new network namespace and drop privileges before Python starts.
   Isolation failure must fail the check.
3. Only once separately authorized for remote inspection, compare already
   existing public PR, file, run, attempt, job and artifact metadata against
   the criteria above. Match IDs, timestamps, SHA, origin and expiry without
   downloading artifacts. Record unavailable evidence as unknown.

Throughout the audit, leave the notifier disabled. Do not look up credentials,
change settings, upload reservations, dispatch or rerun workflows, or send
test messages.
