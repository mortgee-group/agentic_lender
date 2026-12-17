"""WA-03 read-only reservation check. No transport implementation or CLI.

Supply WA-02's get_json contract (one authenticated, bounded TLS-verified
GitHub GET, no redirects or retries, HTTP 200 only, strict JSON and complete
Link header or None). Require full Actions metadata visibility. Use the same
trusted PR creation time and bounds as WA-01/02 and the executing notifier's
own run ID and SHA from trusted context, never the triggering run or PR.

Future integration must serialize all attempts under one fixed repository-wide
non-cancelling concurrency group on trusted main, covering checks through
reservation. CLEAR only permits attempting a reservation, never sending.
Repeated metadata reads cannot prove atomicity, immediate visibility or
absence of silent administrative deletion before observation. Trust main and
its historical notifier code. Do not infer safety from run success.
"""
import re
from datetime import timedelta
from enum import Enum

from load_android_review_evidence import (
    REPO_ID, ROOT, _Reader, _check, _int, _repo, _time, _utc,
)
from notify_android_review import MAX_HORIZON

WORKFLOW_ID = 417802421
WORKFLOW_NAME = "WhatsApp PR notification"
WORKFLOW_PATH = ".github/workflows/whatsapp-pr.yml"
WORKFLOW_ROUTE = f"/actions/workflows/{WORKFLOW_ID}"
MARGIN = timedelta(minutes=5)
MAX_ARTIFACTS = 40


class Decision(Enum):
    CLEAR = "clear"
    RESERVED = "reserved"
    INDETERMINATE = "indeterminate"


def reservation_name(pr_number):
    """The sole namespace for all heads, notifier revisions and attempts."""
    return f"android-review-pr-{_int(pr_number)}"


def _origin(reader, run_id, sha):
    route = f"/actions/runs/{_int(run_id)}"
    run = reader.detail(route)
    _check(_int(run["id"]) == run_id and run["url"] == ROOT + route
           and _int(run["workflow_id"]) == WORKFLOW_ID
           and run["workflow_url"] == ROOT + WORKFLOW_ROUTE
           and run["path"] == WORKFLOW_PATH and run["name"] == WORKFLOW_NAME
           and run["event"] in ("schedule", "workflow_run")
           and run["head_branch"] == "main" and run["head_sha"] == sha
           and re.fullmatch("[0-9a-f]{40}", sha))
    _repo(run["repository"])
    _repo(run["head_repository"])
    return run


def _context(reader, current_run_id, current_sha):
    repo = reader.detail()
    _repo(repo)
    _check(repo["default_branch"] == "main" and repo["url"] == ROOT)
    workflow = reader.detail(WORKFLOW_ROUTE)
    _check(_int(workflow["id"]) == WORKFLOW_ID
           and workflow["url"] == ROOT + WORKFLOW_ROUTE
           and workflow["name"] == WORKFLOW_NAME and workflow["path"] == WORKFLOW_PATH
           and workflow["state"] == "active")
    caller = _origin(reader, current_run_id, current_sha)
    _check(caller["status"] == "in_progress")
    return caller


def _timestamp(value):
    _check(re.fullmatch(r"[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z", value))
    return _time(value)


def _snapshot(reader, name, created, now, required, current_run_id, current_sha):
    caller = _context(reader, current_run_id, current_sha)
    runs = {current_run_id: caller}
    context = caller["event"], _int(caller["run_attempt"])
    rows = reader.pages("/actions/artifacts", "id", MAX_ARTIFACTS,
                        field="artifacts", name=name)
    evidence = []
    for row in rows:
        artifact_id = row["id"]
        url = f"{ROOT}/actions/artifacts/{artifact_id}"
        _check(row["name"] == name and row["url"] == url
               and row["archive_download_url"] == url + "/zip"
               and row["expired"] is False)
        start = _timestamp(row["created_at"])
        expiry = _timestamp(row["expires_at"])
        _check(created <= start <= now and expiry - start > required
               and expiry > now + MARGIN)
        stub = row["workflow_run"]
        _check(_int(stub["repository_id"]) == REPO_ID
               and _int(stub["head_repository_id"]) == REPO_ID
               and stub["head_branch"] == "main")
        rid, sha = _int(stub["id"]), stub["head_sha"]
        if rid not in runs:
            runs[rid] = _origin(reader, rid, sha)
        run = runs[rid]
        _check(run["head_sha"] == sha)
        evidence.append((artifact_id, start, expiry, rid, sha, run["event"]))
    return context, evidence


def check_reservation(get_json, *, pr_number, pr_created_at, activation, now,
                      horizon, retention_minimum, current_run_id, current_sha):
    """Return a Decision. Supply aware datetimes and a positive <=24h timedelta.

    retention_minimum is a trusted lower bound for all relevant reservations
    throughout the window (timedelta or None if unknown). Only an empty
    inventory requires this guarantee. No settings are queried or changed.
    """
    try:
        name = reservation_name(pr_number)
        created, now = _utc(pr_created_at), _utc(now)
        _check(type(horizon) is timedelta and timedelta(0) < horizon <= MAX_HORIZON
               and max(_utc(activation), now - horizon) <= created <= now)
        # Use the maximum horizon even if a particular run scans a shorter window.
        required = MAX_HORIZON + MARGIN
        reader = _Reader(get_json)
        params = (reader, name, created, now, required, current_run_id, current_sha)
        context, first = _snapshot(*params)
        _check(_snapshot(*params) == (context, first))
        if first:
            return Decision.RESERVED
        _check(type(retention_minimum) is timedelta and retention_minimum > required)
        return Decision.CLEAR
    except Exception:
        # Transport errors can contain sensitive headers, URLs or response bodies.
        return Decision.INDETERMINATE
