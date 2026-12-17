"""Offline only. Run directly or with unittest discovery."""
import unittest
from copy import deepcopy
from datetime import datetime, timedelta, timezone
from unittest.mock import patch

import load_android_review_evidence as adapter
from notify_android_review import select_android_review

ROOT = "https://api.github.com/repos/mortgee-group/agentic_lender"
NUMERIC = "https://api.github.com/repositories/1412320368"
BASE = "6d6c85d277e0cd5a7872090df903affc95a29f2b"
HEAD = "801a6e41532e2cf788be32416b257a1da2a1912d"
MERGE = "de7f96c802dd30e06132f3d591aecb4afdef712a"
NOW = datetime(2026, 12, 16, 12, tzinfo=timezone.utc)
BOUNDS = dict(now=NOW, activation=NOW-timedelta(hours=2), horizon=timedelta(days=1))
PULLS = ROOT + "/pulls?state=open&base=main&sort=created&direction=desc&per_page=20&page=1"
PR = ROOT + "/pulls/49"
FILES = PR + "/files?per_page=20&page=1"
RUNS = ROOT + "/actions/workflows/387275511/runs?head_sha=" + HEAD + "&event=pull_request&per_page=20&page=1"
RUN = ROOT + "/actions/runs/49762787734"
JOBS = RUN + "/attempts/1/jobs?per_page=20&page=1"


class EvidenceTests(unittest.TestCase):
    def setUp(self):
        repo = dict(id=1412320368, full_name="mortgee-group/agentic_lender", default_branch="main")
        short = dict(id=repo["id"], name="agentic_lender", url=ROOT)
        link = dict(id=5861704367, number=49, head=dict(sha=HEAD, repo=short.copy()),
                    base=dict(ref="main", sha=BASE, repo=short.copy()))
        pr = dict(link, head=dict(sha=HEAD, repo=repo), base=dict(ref="main", sha=BASE, repo=repo),
                  state="open", draft=False, merge_commit_sha=MERGE,
                  html_url="https://github.com/mortgee-group/agentic_lender/pull/49",
                  created_at="2026-12-16T13:00:00+02:00")
        success = dict(status="completed", conclusion="success")
        run = dict(**success, id=49762787734, run_number=12, run_attempt=1,
                   workflow_id=387275511, name="Mobile CI and delivery",
                   path=".github/workflows/mobile.yml", event="pull_request",
                   head_sha=HEAD, repository=repo, head_repository=repo, pull_requests=[link])
        jobs = [dict(**success, id=i, name=name, run_id=run["id"], head_sha=HEAD,
                     run_attempt=1, completed_at="2026-12-16T12:00:00Z")
                for i, name in enumerate(("Secret scan", "Android checks",
                                          "Distribute verified staging APK"), 1)]
        jobs[-1]["conclusion"] = "skipped"
        self.data = {ROOT: repo, PULLS: [pr], PR: dict(pr, changed_files=1),
                     FILES: [dict(filename="ALMobile/new", status="renamed",
                                  previous_filename="docs/old", patch="omit")],
                     RUNS: dict(total_count=1, workflow_runs=[run]), RUN: run,
                     JOBS: dict(total_count=3, jobs=jobs)}
        self.links = {}
        self.calls = []
        self.second = {}

    def get(self, url):
        self.assertIn(url, self.data)
        self.calls.append(url)
        body = self.data[url]
        if self.calls.count(url) == 2:
            body = self.second.get(url, body)
        return deepcopy(body), self.links.get(url)

    def load(self, **changes):
        return adapter.load_android_review_evidence(self.get, **dict(BOUNDS, **changes))

    def reject(self):
        with self.assertRaises(ValueError):
            self.load()

    def test_entry_point(self):
        result = self.load()
        self.assertEqual(select_android_review(**result, **BOUNDS), (49, HEAD))
        pr, = result["prs"]["items"]
        self.assertNotIn("merge_commit_sha", pr)
        self.assertEqual(pr["created_at"], NOW-timedelta(hours=1))
        self.assertEqual(pr["files"]["items"], [dict(filename="ALMobile/new",
                         status="renamed", previous_filename="docs/old")])
        run, = pr["runs"]["items"]
        self.assertEqual(run["jobs"]["items"][0]["completed_at"], NOW)
        for url in (PR, RUNS, RUN):
            self.assertGreater(self.calls.index(url, self.calls.index(JOBS)+1), self.calls.index(JOBS))

    def test_bounds(self):
        for horizon in (timedelta(), timedelta(hours=25)):
            with self.assertRaises(ValueError):
                self.load(horizon=horizon)
        with self.assertRaises(ValueError):
            self.load(now=NOW.replace(tzinfo=None))
        self.assertFalse(self.calls)
        self.assertEqual(self.load(activation=NOW)["prs"]["items"], [])
        self.assertNotIn(PR, self.calls)

    def test_bad_evidence(self):
        for url, path, value in [
            (ROOT, ["default_branch"], "dev"), (ROOT, ["id"], True),
            (PR, ["created_at"], "2026-12-16T11:00:00"),
            (PR, ["changed_files"], 2), (PR, ["changed_files"], 501),
            (RUN, ["event"], "push"), (RUN, ["workflow_id"], 1),
            (RUN, ["head_sha"], MERGE), (RUN, ["pull_requests"], []),
            (RUN, ["pull_requests"], [{}, {}]), (RUN, ["pull_requests", 0, "id"], 49),
            (RUN, ["pull_requests", 0, "base", "repo", "url"], ROOT + "/other"),
            (RUN, ["pull_requests", 0, "head", "repo", "name"], "other"),
            (RUNS, ["total_count"], 2), (RUNS, ["workflow_runs"], {}),
            (JOBS, ["total_count"], 2), (JOBS, ["jobs", 1, "id"], 1),
            (JOBS, ["jobs", 0, "head_sha"], MERGE), (JOBS, ["jobs", 0, "run_id"], 2),
            (JOBS, ["jobs", 0, "run_attempt"], True),
            (JOBS, ["jobs", 0, "completed_at"], "2026-12-16T12:00:00"),
        ]:
            with self.subTest(url=url, path=path, value=value):
                target = self.data[url]
                for key in path[:-1]:
                    target = target[key]
                with patch.dict(target, {path[-1]: value}):
                    self.reject()

    def test_pagination(self):
        self.data[PR]["changed_files"] = 21
        self.data[FILES] = [dict(filename=f"ALMobile/{i}", status="added") for i in range(20)]
        page2 = FILES[:-1] + "2"
        self.data[page2] = [dict(filename="docs/new", status="modified")]
        self.reject()
        for bad in (page2.replace("api.github.com", "example.org"),
                    page2.replace("49", "50"), page2 + "&extra=1", page2 + "&extra=", FILES,
                    page2.replace(ROOT, NUMERIC + "0")):
            self.links[FILES] = f'<{bad}>; rel="next"'
            self.reject()
        self.assertNotIn(page2, self.calls)
        self.links[FILES] = f'<{page2}>; rel="next", <{page2}>; rel="last"'
        self.links[page2] = f'<{FILES}>; rel="prev"'
        self.assertEqual(self.load()["prs"]["items"][0]["files"]["total_count"], 21)
        numeric_page2 = page2.replace(ROOT, NUMERIC)
        self.links[FILES] = f'<{numeric_page2}>; rel="next", <{numeric_page2}>; rel="last"'
        self.links[page2] = f'<{FILES.replace(ROOT, NUMERIC)}>; rel="prev"'
        self.assertEqual(self.load()["prs"]["items"][0]["files"]["total_count"], 21)
        self.assertNotIn(numeric_page2, self.calls)
        self.data[page2] = self.data[FILES][:1]
        self.reject()

    def test_caps_and_inventory(self):
        with patch.object(adapter, "MAX_CALLS", 2):
            self.reject()
            self.assertEqual(self.calls, [ROOT, PULLS])
        self.data[PULLS] *= 2
        self.reject()
        with patch.object(adapter, "MAX_PRS", 1):
            self.reject()

    def test_drift(self):
        for url, change in [(PR, dict(head=dict(sha=MERGE, repo=self.data[ROOT]))),
                            (PR, dict(base=dict(self.data[PR]["base"], sha=MERGE))),
                            (RUN, dict(run_attempt=2)), (RUNS, dict(total_count=0, workflow_runs=[]))]:
            with self.subTest(url=url):
                self.calls.clear()
                self.second = {url: dict(self.data[url], **change)}
                self.reject()
                self.assertIn(JOBS, self.calls)

    def test_forks_deleted_heads_and_drafts_do_not_mask_ready_same_repo_pr(self):
        for number, repo in ((50, {"id": 900, "full_name": "someone/fork"}), (51, None)):
            raw = dict(self.data[PR], number=number, id=number, head=dict(sha=HEAD, repo=repo))
            self.data[PULLS].append(raw)
        self.data[PULLS].append(dict(self.data[PR], id=52, number=52, draft=True,
                                     html_url="https://github.com/mortgee-group/agentic_lender/pull/52"))
        self.assertEqual(select_android_review(**self.load(), **BOUNDS), (49, HEAD))
        for number in (50, 51, 52):
            self.assertNotIn(ROOT + f"/pulls/{number}", self.calls)

    def test_new_run_after_jobs(self):
        new = dict(self.data[RUN], id=99, run_number=13, status="queued", conclusion=None)
        self.data[ROOT + "/actions/runs/99"] = new
        self.second[RUNS] = dict(total_count=2, workflow_runs=[new, self.data[RUN]])
        self.reject()
        self.assertIn(JOBS, self.calls)

    def test_no_fallback(self):
        old = dict(self.data[RUN], id=7, run_number=11)
        self.data[ROOT + "/actions/runs/7"] = old
        self.data[RUNS].update(total_count=2, workflow_runs=[self.data[RUN], old])
        for status, conclusion in [("completed", "failure"), ("queued", None)]:
            self.data[RUN].update(status=status, conclusion=conclusion)
            self.assertIsNone(select_android_review(**self.load(), **BOUNDS))
        self.data[RUN]["pull_requests"] = []
        self.reject()


if __name__ == "__main__":
    unittest.main()
