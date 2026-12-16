"""Offline selector. Inputs are trusted, normalized plain dicts, lists and datetimes.

The adapter must authenticate provenance, project only the metadata used here,
resolve repository IDs to canonical names and parse timestamps as aware datetimes.
Each batch (PRs, files, runs, jobs) has complete=True, total_count and items.
Verify all pages against authoritative counts, limits and a stable snapshot.
Never certify truncated, missing, ambiguous or inconsistent results as complete.

For each PR supply all relevant mobile pull_request runs for this head, one
fresh detail per run with its current run_attempt. Never filter by outcome or
drop uncertain associations. Recheck PR head, latest workflow run and attempt
after fetching files and jobs. Bind jobs.run_id and jobs.run_attempt from the
specific /actions/runs/{id}/attempts/{attempt}/jobs request, verifying returned
job identities. No combined attempts. Only the newest run needs jobs.
Use the actual run head_sha and pull_requests association, never substitute
the PR head for a synthetic merge SHA. An unverifiable head is ineligible.
"""

import re
from datetime import datetime, timedelta, timezone

REPO = "mortgee-group/agentic_lender"
MAX_HORIZON = timedelta(hours=24)


def _require(condition):
    if not condition:
        raise ValueError


def _positive(value):
    _require(type(value) is int and value > 0)
    return value


def _repository(repo):
    _require(_positive(repo["id"]) == 1412320368 and repo["full_name"] == REPO)


def _utc(value):
    _require(type(value) is datetime and value.utcoffset() is not None)
    return value.astimezone(timezone.utc)


def _batch(batch):
    items = batch["items"]
    _require(batch["complete"] is True and type(items) is list
             and type(batch["total_count"]) is int and batch["total_count"] == len(items)
             and all(type(item) is dict for item in items))
    return items


def _files(batch):
    names = set()
    for file in _batch(batch):
        name = file["filename"]
        _require(name not in names)
        names.add(name)
        status = file["status"]
        _require(status in ("added", "modified", "removed", "renamed", "copied", "changed"))
        paths = [name]
        if status == "renamed" or "previous_filename" in file:
            paths.append(file["previous_filename"])
        for path in paths:
            _require(type(path) is str and "\x00" not in path and "\\" not in path
                     and all(part not in ("", ".", "..") for part in path.split("/"))
                     and path.split("/")[0].casefold() != ".github")
    _require(any(name.startswith("ALMobile/") for name in names))


def _identity(pr, number, head):
    _require(_positive(pr["number"]) == number and pr["base"]["ref"] == "main"
             and pr["head"]["sha"] == head)
    _repository(pr["base"]["repo"])
    _repository(pr["head"]["repo"])


def _latest(batch, number, head):
    runs = {}
    ids = set()
    for run in _batch(batch):
        _require(_positive(run["workflow_id"]) == 387275511
                 and run["name"] == "Mobile CI and delivery"
                 and run["path"] == ".github/workflows/mobile.yml"
                 and run["event"] == "pull_request" and run["head_sha"] == head)
        _repository(run["repository"])
        _repository(run["head_repository"])
        links = run["pull_requests"]
        _require(type(links) is list and len(links) == 1)
        _identity(links[0], number, head)
        sequence = _positive(run["run_number"])
        run_id = _positive(run["id"])
        _positive(run["run_attempt"])
        _require(sequence not in runs and run_id not in ids)
        ids.add(run_id)
        runs[sequence] = run
    return runs[max(runs)]


def _success(item):
    _require(item["status"] == "completed" and item["conclusion"] == "success")


def _candidate(pr, number, cutoff, now):
    head = pr["head"]["sha"]
    _require(re.fullmatch("[0-9a-f]{40}", head) and pr["state"] == "open"
             and pr["draft"] is False
             and pr["html_url"] == f"https://github.com/{REPO}/pull/{number}")
    _identity(pr, number, head)
    created = _utc(pr["created_at"])
    _require(cutoff <= created <= now)
    _files(pr["files"])
    run = _latest(pr["runs"], number, head)
    _success(run)
    jobs = run["jobs"]
    _require(_positive(jobs["run_id"]) == run["id"]
             and _positive(jobs["run_attempt"]) == run["run_attempt"])
    needed = {"Secret scan", "Android checks"}
    found = set()
    for job in _batch(jobs):
        _require(_positive(job["run_id"]) == run["id"] and type(job["name"]) is str)
        if "run_attempt" in job:
            _require(_positive(job["run_attempt"]) == run["run_attempt"])
        name = job["name"]
        if name in needed:
            _require(name not in found)
            _success(job)
            _require(created <= _utc(job["completed_at"]) <= now)
            found.add(name)
    _require(found == needed)
    return number, head


def select_android_review(repository, prs, *, activation, now, horizon):
    """Return the lowest eligible (number, head_sha), or None. Bounds inclusive.

    Invalid global metadata or duplicate PR numbers invalidate the snapshot.
    Invalid per-PR evidence disqualifies that PR. No persistence or dedup across calls.
    """
    try:
        _repository(repository)
        _require(repository["default_branch"] == "main"
                 and type(horizon) is timedelta and timedelta(0) < horizon <= MAX_HORIZON)
        now = _utc(now)
        cutoff = max(_utc(activation), now - horizon)
        seen = set()
        best = None
        for pr in _batch(prs):
            number = _positive(pr["number"])
            _require(number not in seen)
            seen.add(number)
            try:
                candidate = _candidate(pr, number, cutoff, now)
            except (KeyError, TypeError, ValueError, OverflowError):
                continue
            if best is None or candidate < best:
                best = candidate
        return best
    except (KeyError, TypeError, ValueError, OverflowError):
        return None
