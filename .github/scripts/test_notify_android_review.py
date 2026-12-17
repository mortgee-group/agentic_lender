"""Synthetic snapshots only. Run directly or via unittest discovery."""
import unittest
from copy import deepcopy
from datetime import datetime, timedelta, timezone

from notify_android_review import select_android_review

NOW = datetime(2026, 12, 16, 12, tzinfo=timezone.utc)
HOUR = timedelta(hours=1)
HEAD = "a1" * 20
REPO = dict(id=1412320368, full_name="mortgee-group/agentic_lender", default_branch="main")


def batch(*items):
    return dict(complete=True, total_count=len(items), items=list(items))


def fixture(number=7):
    link = dict(number=number, head=dict(repo=REPO.copy(), sha=HEAD),
                base=dict(repo=REPO.copy(), ref="main"))
    success = dict(status="completed", conclusion="success")
    jobs = batch(*(dict(name=name, run_id=91, completed_at=NOW, **success)
                   for name in ("Secret scan", "Android checks")))
    jobs.update(run_id=91, run_attempt=1)
    run = dict(id=91, run_number=12, run_attempt=1, workflow_id=387275511,
               name="Mobile CI and delivery", path=".github/workflows/mobile.yml",
               event="pull_request", repository=REPO.copy(), head_repository=REPO.copy(),
               head_sha=HEAD, pull_requests=[deepcopy(link)], jobs=jobs, **success)
    return dict(**link, state="open", draft=False, created_at=NOW-HOUR,
                html_url=f"https://github.com/mortgee-group/agentic_lender/pull/{number}",
                files=batch(dict(filename="ALMobile/app/build.gradle", status="modified")),
                runs=batch(run))


def choose(*prs, **options):
    args = dict(repository=REPO, prs=batch(*prs), activation=NOW-2*HOUR,
                now=NOW, horizon=3*HOUR)
    args.update(options)
    return select_android_review(**args)


class SelectorTests(unittest.TestCase):
    def test_orders(self):
        pr = fixture()
        run = pr["runs"]["items"][0]
        pr["runs"] = batch()
        self.assertIsNone(choose(pr))
        pr["runs"] = batch(run)
        self.assertEqual(choose(pr), (7, HEAD))
        pr["draft"] = True
        self.assertIsNone(choose(pr))
        pr["draft"] = False
        self.assertEqual(choose(pr), (7, HEAD))

    def test_multiple(self):
        for numbers in [(9, 3), (3, 9)]:
            self.assertEqual(choose(*map(fixture, numbers)), (3, HEAD))
        self.assertIsNone(choose(fixture(), fixture()))

    def test_corrupt_metadata(self):
        for path, values in {
            "state": ["closed"], "draft": [0, None], "number": [True, 0, -1, 7.0],
            "html_url": [fixture()["html_url"]+"/", None],
            "base.ref": ["release"], "base.repo.id": [1], "head.repo.full_name": ["other"],
            "head.sha": ["b"*40, HEAD.upper(), HEAD[:-1], None],
            "files": [batch(), batch(None)], "runs": [batch(None)],
            "file.filename": ["ALMobile/", "ALMobile/../other", "other/ALMobile/x", None],
            "file.status": ["renamed", "unknown"],
            "run.workflow_id": [2, 387275511.0], "run.name": ["Mobile CI"],
            "run.path": ["mobile.yml"], "run.event": ["push", "pull_request_target"],
            "run.head_sha": ["c"*40], "run.head_repository.id": [1],
            "run.repository.full_name": ["fork"], "run.pull_requests": [[], [{}, {}]],
            "link.number": [8], "link.base.ref": ["dev"], "link.head.sha": ["d"*40],
            "link.head.repo.id": [2], "link.base.repo.full_name": ["other"],
            "run.run_attempt": [True, 0, 2], "jobs.run_id": [92],
            "jobs.run_attempt": [True, 2], "android.run_id": [92],
            "android.name": ["Android checks ", "Secret scan"],
            "scan.name": ["secret scan"], "scan.status": ["queued"],
            "scan.conclusion": ["failure"], "android.conclusion": ["skipped", None],
            "android.status": ["in_progress"],
            "created_at": [NOW-4*HOUR, NOW+HOUR, NOW.replace(tzinfo=None)],
            "android.completed_at": [NOW-4*HOUR, NOW+HOUR, NOW.replace(tzinfo=None)],
        }.items():
            for value in [*values, ...]:
                with self.subTest(path=path, value=value):
                    pr = fixture()
                    run = pr["runs"]["items"][0]
                    jobs = run["jobs"]
                    scan, android = jobs["items"]
                    targets = dict(run=run, jobs=jobs, scan=scan, android=android,
                                   link=run["pull_requests"][0], file=pr["files"]["items"][0])
                    keys = path.split(".")
                    target = targets[keys.pop(0)] if keys[0] in targets else pr
                    for key in keys[:-1]:
                        target = target[key]
                    if value is ...:
                        del target[keys[-1]]
                    else:
                        target[keys[-1]] = value
                    self.assertIsNone(choose(pr))

    def test_consistently_invalid_identity(self):
        for head in [HEAD.upper(), HEAD[:-1], "g"*40, HEAD+"\n"]:
            pr = fixture()
            run = pr["runs"]["items"][0]
            pr["head"]["sha"] = run["head_sha"] = run["pull_requests"][0]["head"]["sha"] = head
            self.assertIsNone(choose(pr))
        self.assertIsNone(choose(fixture(True)))

    def test_missing_or_duplicate_checks(self):
        pr = fixture()
        jobs = pr["runs"]["items"][0]["jobs"]
        scan, android = jobs["items"]
        for items in [(scan,), (android,), (scan, android, scan)]:
            jobs.update(batch(*items))
            self.assertIsNone(choose(pr))

    def test_incomplete(self):
        for index in range(4):
            for bad in [dict(complete=1), dict(complete=False), dict(total_count=9)]:
                pr = fixture()
                prs = batch(pr)
                batches = [prs, pr["files"], pr["runs"], pr["runs"]["items"][0]["jobs"]]
                batches[index].update(bad)
                self.assertIsNone(choose(prs=prs))

    def test_wiring(self):
        pr = fixture()
        mobile = pr["files"]["items"][0]
        for extra in [dict(filename=".github/actions/a", status="added"),
                      dict(filename="ALMobile/new", status="renamed",
                           previous_filename=".github/workflows/mobile.yml"),
                      dict(filename="docs/x", status="renamed", previous_filename="ALMobile/x")]:
            pr["files"] = batch(mobile, extra) if extra["filename"] != "docs/x" else batch(extra)
            self.assertIsNone(choose(pr))

    def test_latest_only(self):
        pr = fixture()
        old = pr["runs"]["items"][0]
        latest = dict(old, run_number=13, id=92, jobs=deepcopy(old["jobs"]))
        latest["jobs"]["run_id"] = 92
        for job in latest["jobs"]["items"]:
            job["run_id"] = 92
        for change in [dict(conclusion="failure"), dict(status="queued"),
                       dict(conclusion="skipped"), dict(pull_requests=[]),
                       dict(jobs=None), dict(run_number=12), dict(run_number=None)]:
            for pair in [(old, dict(latest, **change)), (dict(latest, **change), old)]:
                pr["runs"] = batch(*pair)
                self.assertIsNone(choose(pr))
        pr["runs"] = batch(latest, old)
        latest["run_attempt"] = 2
        self.assertIsNone(choose(pr))
        latest["jobs"]["run_attempt"] = 2
        self.assertEqual(choose(pr), (7, HEAD))
        latest["jobs"]["items"][0]["run_attempt"] = 1
        self.assertIsNone(choose(pr))

    def test_limits(self):
        naive = NOW.replace(tzinfo=None)
        for args in [dict(now=naive), dict(activation=naive), dict(activation=NOW),
                     dict(horizon=HOUR/2), dict(horizon=25*HOUR), dict(horizon=-HOUR),
                     dict(horizon=timedelta()), dict(repository=dict(REPO, id=1)),
                     dict(repository=dict(REPO, full_name="other")),
                     dict(repository=dict(REPO, default_branch="dev"))]:
            self.assertIsNone(choose(fixture(), **args))
        self.assertEqual(choose(fixture(), horizon=HOUR, activation=NOW-HOUR), (7, HEAD))


if __name__ == "__main__":
    unittest.main()
