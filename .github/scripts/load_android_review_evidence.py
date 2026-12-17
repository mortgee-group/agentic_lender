"""Offline WA-02 adapter. No default transport or CLI.

Call select_android_review(**load_android_review_evidence(get_json, **bounds),
                           **bounds) with the same activation, now and horizon.
get_json(absolute_url) must perform one bounded, TLS-verified GET, never follow
redirects, require HTTP 200 and valid JSON, and return (decoded_body, link).
link is the entire Link header or None if absent. Propagate transport errors.
Discard the whole snapshot on any exception. Never retry using older evidence.

Returns {repository: {id, full_name, default_branch}, prs: batch}. Every batch
is {complete: True, total_count: int, items: list}. PRs contain number, state,
draft, html_url, created_at, head {sha, repo}, base {ref, repo}, files and runs.
Nested repos contain id/full_name. Files contain filename, status and optional
previous_filename. Runs contain id, run_number, run_attempt, workflow_id, name,
path, event, head_sha, repository, head_repository, status, conclusion and
pull_requests [{number, head, base}]. Only the highest run_number has jobs,
a batch with extra run_id and run_attempt. Jobs contain run_id, run_attempt,
name, status, conclusion and completed_at. Times are UTC datetimes (unfinished
jobs may have None). WA-01 decides eligibility, including paths and outcomes.

Assumes GitHub's open PR inventory has dense pages and truthful Link headers
(no total_count). Reject even a full terminal inventory page without proof of
exhaustion. Link may use the canonical repository route or its exact numeric
repository alias; neither URL is followed. Repeated reads
detect observed drift but cannot provide atomicity or prevent later changes.
"""
import re
from datetime import datetime, timedelta, timezone
from urllib.parse import parse_qsl, urlencode

from notify_android_review import MAX_HORIZON, REPO

REPO_ID = 1412320368
ROOT = f"https://api.github.com/repos/{REPO}"
NUMERIC_ROOT = f"https://api.github.com/repositories/{REPO_ID}"
WORKFLOW = 387275511
PAGE = 20
MAX_PRS = 39
MAX_CALLS = 200
MAX_FILES = 500
MAX_RUNS = 40
MAX_JOBS = 100


def _check(ok):
    if not ok:
        raise ValueError("Invalid or incomplete GitHub evidence")


def _int(value, minimum=1):
    _check(type(value) is int and value >= minimum)
    return value


def _utc(value):
    _check(type(value) is datetime and value.utcoffset() is not None)
    return value.astimezone(timezone.utc)


def _time(value):
    _check(type(value) is str and re.fullmatch(
        r"\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(?:\.\d+)?(?:Z|[+-]\d\d:\d\d)", value))
    return _utc(datetime.fromisoformat(value.replace("Z", "+00:00")))


def _batch(items):
    return dict(complete=True, total_count=len(items), items=items)


def _repo(raw, association=False):
    _check(_int(raw["id"]) == REPO_ID)
    if association:
        _check(raw["url"] == ROOT and raw["name"] == "agentic_lender"
               and raw.get("full_name", REPO) == REPO)
    else:
        _check(raw["full_name"] == REPO)
    return dict(id=raw["id"], full_name=REPO)


def _links(header, endpoint, query, page, last):
    if header is None:
        return False
    _check(type(header) is str and len(header) <= 4096)
    links = {}
    for part in header.split(","):
        match = re.fullmatch(r'<([^<>\s]+)>;\s*rel="(first|prev|next|last)"', part.strip())
        _check(match)
        url, rel = match.groups()
        alias = NUMERIC_ROOT + endpoint[len(ROOT):]
        prefix = next((base + "?" for base in (endpoint, alias)
                       if url.startswith(base + "?")), None)
        _check(rel not in links and prefix is not None)
        pairs = parse_qsl(url[len(prefix):], keep_blank_values=True,
                          strict_parsing=True, max_num_fields=8)
        params = dict(pairs)
        _check(len(params) == len(pairs) and "#" not in url)
        target = params.pop("page", "")
        _check(params == query and re.fullmatch("[1-9][0-9]{0,3}", target))
        links[rel] = int(target)
    expected = dict(first=1, prev=page-1, next=page+1, last=last)
    for rel, target in links.items():
        if rel in ("first", "prev"):
            _check(page > 1)
        if rel == "last":
            _check("next" in links and target > page)
            if last is None:
                _check(target <= (MAX_PRS + PAGE - 1) // PAGE)
                continue
        _check(target == expected[rel])
    return "next" in links


class _Reader:
    def __init__(self, get_json):
        self.get_json = get_json
        self.calls = 0

    def get(self, url):
        self.calls += 1
        _check(self.calls <= MAX_CALLS)
        response = self.get_json(url)
        _check(type(response) is tuple and len(response) == 2)
        return response

    def detail(self, path=""):
        body, link = self.get(ROOT + path)
        _check(type(body) is dict and link is None)
        return body

    def pages(self, path, key, cap, *, field=None, count=None, **filters):
        endpoint = ROOT + path
        query = dict(filters, per_page=str(PAGE))
        seen = set()
        items = []
        if count is not None:
            _check(_int(count, 0) <= cap)
        for page in range(1, (cap + PAGE - 1) // PAGE + 1):
            body, header = self.get(endpoint + "?" + urlencode(dict(query, page=page)))
            if field:
                _check(type(body) is dict)
                total = _int(body["total_count"], 0)
                _check(total <= cap and count in (None, total))
                count = total
                body = body[field]
            _check(type(body) is list and len(body) <= PAGE and len(items)+len(body) <= cap)
            last = None if count is None else max(1, (count + PAGE - 1) // PAGE)
            more = _links(header, endpoint, query, page, last)
            if count is None:
                _check(more == (len(body) == PAGE))
            else:
                _check(len(body) == min(PAGE, count-len(items)) and more == (page < last))
            _check(page == 1 or body)
            for item in body:
                _check(type(item) is dict)
                identity = item[key]
                if key == "filename":
                    _check(type(identity) is str and identity)
                else:
                    _int(identity)
                _check(identity not in seen)
                seen.add(identity)
                items.append(item)
            if not more:
                return items
        raise ValueError("Pagination cap exceeded")


def _identity(raw, association=False):
    head, base = raw["head"], raw["base"]
    _check(base["ref"] == "main" and re.fullmatch("[0-9a-f]{40}", head["sha"]))
    return dict(number=_int(raw["number"]),
                head=dict(sha=head["sha"], repo=_repo(head["repo"], association)),
                base=dict(ref="main", repo=_repo(base["repo"], association)))


def _pr(raw):
    identity = _identity(raw)
    _check(raw["state"] == "open" and type(raw["draft"]) is bool
           and raw["html_url"] == f"https://github.com/{REPO}/pull/{identity['number']}")
    return dict(**identity, state="open", draft=raw["draft"], html_url=raw["html_url"],
                created_at=_time(raw["created_at"]))


def _outcome(raw):
    status, conclusion = raw["status"], raw["conclusion"]
    _check(type(status) is str and status and
           (conclusion is None or type(conclusion) is str and conclusion))
    return dict(status=status, conclusion=conclusion)


def _run(raw, pr):
    _check(_int(raw["workflow_id"]) == WORKFLOW and raw["event"] == "pull_request"
           and raw["path"] == ".github/workflows/mobile.yml"
           and raw["name"] == "Mobile CI and delivery" and raw["head_sha"] == pr["head"]["sha"])
    links = raw["pull_requests"]
    _check(type(links) is list and len(links) == 1 and _int(links[0]["id"]) == pr["id"])
    link = _identity(links[0], True)
    _check(link == _identity(pr))
    return dict(**_outcome(raw), id=_int(raw["id"]), run_number=_int(raw["run_number"]),
                run_attempt=_int(raw["run_attempt"]), workflow_id=WORKFLOW, event=raw["event"],
                head_sha=raw["head_sha"], name=raw["name"], path=raw["path"],
                repository=_repo(raw["repository"]), head_repository=_repo(raw["head_repository"]),
                pull_requests=[link])


def _runs(reader, pr):
    rows = reader.pages(f"/actions/workflows/{WORKFLOW}/runs", "id", MAX_RUNS,
                        field="workflow_runs", head_sha=pr["head"]["sha"], event="pull_request")
    runs = {}
    for row in rows:
        run = _run(row, pr)
        number = run["run_number"]
        _check(number not in runs)
        detail = reader.detail(f"/actions/runs/{run['id']}")
        _check(_run(detail, pr) == run)
        runs[number] = run
    return [runs[n] for n in sorted(runs)]


def _jobs(reader, run):
    rid, attempt = run["id"], run["run_attempt"]
    rows = reader.pages(f"/actions/runs/{rid}/attempts/{attempt}/jobs", "id",
                        MAX_JOBS, field="jobs")
    jobs = []
    for row in rows:
        _check(_int(row["run_id"]) == rid and _int(row["run_attempt"]) == attempt
               and row["head_sha"] == run["head_sha"] and type(row["name"]) is str)
        end = row["completed_at"]
        _check(end is not None or row["status"] != "completed")
        jobs.append(dict(**_outcome(row), name=row["name"], run_id=rid, run_attempt=attempt,
                         completed_at=None if end is None else _time(end)))
    return dict(**_batch(jobs), run_id=rid, run_attempt=attempt)


def _file(row):
    result = dict(filename=row["filename"], status=row["status"])
    _check(type(result["status"]) is str)
    if "previous_filename" in row or row["status"] == "renamed":
        _check(type(row["previous_filename"]) is str)
        result["previous_filename"] = row["previous_filename"]
    return result


def _inventory(reader):
    rows = reader.pages("/pulls", "number", MAX_PRS, state="open", base="main",
                        sort="created", direction="desc")
    ids = set()
    inventory = []
    for row in rows:
        pid = _int(row["id"])
        _check(pid not in ids)
        ids.add(pid)
        head_repo = row["head"]["repo"]
        if head_repo is None or _int(head_repo["id"]) != REPO_ID:
            continue  # An explicitly deleted or foreign head is ineligible.
        pr = _pr(row)
        if not pr["draft"]:
            inventory.append((pid, pr))
    return inventory


def _version(pr):
    base = pr["base"]["sha"]
    merge = pr["merge_commit_sha"]
    _check(re.fullmatch("[0-9a-f]{40}", base) and
           (merge is None or re.fullmatch("[0-9a-f]{40}", merge)))
    return base, merge


def load_android_review_evidence(get_json, *, activation, now, horizon):
    """Return WA-01 keyword arguments or raise. All bounds are explicit."""
    _check(type(horizon) is timedelta and timedelta(0) < horizon <= MAX_HORIZON)
    now = _utc(now)
    cutoff = max(_utc(activation), now-horizon)
    reader = _Reader(get_json)
    repo = reader.detail()
    _check(repo["default_branch"] == "main")
    repository = dict(**_repo(repo), default_branch="main")
    inventory = _inventory(reader)
    snapshots = []
    for pid, pr in inventory:
        if not cutoff <= pr["created_at"] <= now:
            continue
        path = f"/pulls/{pr['number']}"
        detail = reader.detail(path)
        _check(_int(detail["id"]) == pid and _pr(detail) == pr)
        count = _int(detail["changed_files"], 0)
        rows = reader.pages(path + "/files", "filename", MAX_FILES, count=count)
        files = [_file(row) for row in rows]
        del rows
        runs = _runs(reader, detail)
        jobs = _jobs(reader, runs[-1]) if runs else None
        snapshots.append((path, pid, pr, _version(detail), files, runs, jobs))

    _check(_inventory(reader) == inventory)
    items = []
    for path, pid, pr, version, files, runs, jobs in snapshots:
        detail = reader.detail(path)
        _check(_int(detail["id"]) == pid and _pr(detail) == pr
               and _version(detail) == version
               and _int(detail["changed_files"], 0) == len(files))
        _check(_runs(reader, detail) == runs)
        if runs:
            runs[-1]["jobs"] = jobs
        items.append(dict(**pr, files=_batch(files), runs=_batch(runs)))
    return dict(repository=repository, prs=_batch(items))
