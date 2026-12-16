"""Offline fixtures only. Run directly or with unittest discovery."""
import io
import unittest
from contextlib import redirect_stderr, redirect_stdout
from copy import deepcopy
from datetime import datetime, timedelta, timezone

from android_review_reservation import Decision, check_reservation, reservation_name

ROOT = "https://api.github.com/repos/mortgee-group/agentic_lender"
WF = ROOT + "/actions/workflows/417802421"
RUN = ROOT + "/actions/runs/"
LIST = ROOT + "/actions/artifacts?name=android-review-pr-49&per_page=20&page="
REPO = dict(id=1412320368, full_name="mortgee-group/agentic_lender", url=ROOT)
NOW = datetime(2026, 12, 16, 12, tzinfo=timezone.utc)
DAY = timedelta(days=1)
UNKNOWN = Decision.INDETERMINATE


def run(rid, sha):
    return dict(id=rid, url=RUN + str(rid), workflow_url=WF, workflow_id=417802421,
                path=".github/workflows/whatsapp-pr.yml", name="WhatsApp PR notification",
                head_branch="main", head_sha=sha, event="schedule", run_attempt=1,
                repository=REPO.copy(), head_repository=REPO.copy(),
                status="completed", conclusion="failure")


def artifact(aid):
    url = ROOT + "/actions/artifacts/" + str(aid)
    return dict(id=aid, name="android-review-pr-49", url=url, expired=False,
                archive_download_url=url + "/zip", created_at="2026-12-16T11:00:00Z",
                expires_at="2026-12-18T11:00:00Z", size_in_bytes=91,
                workflow_run=dict(id=7, repository_id=1412320368,
                                  head_repository_id=1412320368, head_branch="main",
                                  head_sha="a"*40))


class ReservationTests(unittest.TestCase):
    def setUp(self):
        self.args = dict(pr_number=49, pr_created_at=NOW - timedelta(hours=2),
                         activation=NOW - DAY, now=NOW, horizon=DAY,
                         retention_minimum=2*DAY, current_run_id=8, current_sha="b"*40)
        self.rows = [artifact(91)]
        self.data = {
            ROOT: dict(REPO, default_branch="main"),
            WF: dict(id=417802421, name="WhatsApp PR notification", url=WF,
                     path=".github/workflows/whatsapp-pr.yml", state="active"),
            RUN+"8": dict(run(8, "b"*40), status="in_progress", conclusion=None,
                          event="workflow_run", run_attempt=2),
            RUN+"7": run(7, "a"*40),
        }

    def decide(self, change=None, **options):
        self.calls = []

        def get(url):
            self.calls.append(url)
            if url in (LIST+"1", LIST+"2"):
                offset = 0 if url == LIST+"1" else 20
                body = dict(total_count=len(self.rows), artifacts=self.rows[offset:offset+20])
                link = f'<{LIST}2>; rel="next"' if len(self.rows) > 20 and not offset else None
            else:
                body, link = self.data[url], None
            result = deepcopy(body), link
            return change(url, self.calls.count(url), *result) if change else result

        return check_reservation(get, **{**self.args, **options})

    def test_constant_key_and_failed_previous_revision(self):
        self.assertEqual(reservation_name(49), "android-review-pr-49")
        for conclusion in ("failure", "success", "cancelled"):
            self.data[RUN+"7"]["conclusion"] = conclusion
            self.assertIs(self.decide(retention_minimum=None), Decision.RESERVED)
            self.assertEqual(self.calls, [ROOT, WF, RUN+"8", LIST+"1", RUN+"7"]*2)

    def test_verified_empty(self):
        self.rows.clear()
        self.assertIs(self.decide(pr_created_at=NOW-DAY), Decision.CLEAR)
        self.assertEqual(self.calls, [ROOT, WF, RUN+"8", LIST+"1"]*2)
        for floor in (None, True, DAY, DAY+timedelta(minutes=5)):
            self.assertIs(self.decide(retention_minimum=floor), UNKNOWN)

    def test_short_scan_cannot_lower_retention_floor(self):
        same_day = timedelta(hours=12)
        self.rows[0]["expires_at"] = "2026-12-17T10:00:00Z"
        self.assertIs(self.decide(horizon=same_day), UNKNOWN)
        self.rows.clear()
        self.assertIs(self.decide(horizon=same_day, retention_minimum=DAY), UNKNOWN)
        self.assertIs(self.decide(horizon=same_day, retention_minimum=2*DAY), Decision.CLEAR)

    def test_bad_inputs(self):
        self.rows.clear()
        for key, value in (("pr_number", True), ("pr_number", 0), ("pr_number", "49"),
                           ("activation", NOW), ("now", NOW.replace(tzinfo=None)),
                           ("activation", NOW.replace(tzinfo=None)), ("horizon", 1),
                           ("horizon", DAY+timedelta(seconds=1)), ("horizon", DAY-DAY),
                           ("pr_created_at", NOW-DAY-timedelta(seconds=1)),
                           ("current_run_id", True), ("current_sha", "a"*40)):
            with self.subTest(key=key, value=value):
                self.assertIs(self.decide(**{key: value}), UNKNOWN)

    def test_untrusted_context_even_when_empty(self):
        self.rows.clear()
        for url, changes in [(ROOT, dict(id=9, full_name="other", default_branch="dev")),
                             (WF, dict(id=8, path="other", name="other", url=ROOT)),
                             (RUN+"8", dict(status="completed", event="push", head_branch="dev"))]:
            for key, value in changes.items():
                with self.subTest(url=url, key=key):
                    original = self.data[url]
                    self.data[url] = dict(original, **{key: value})
                    self.assertIs(self.decide(), UNKNOWN)
                    self.data[url] = original

    def test_mimics_and_malformed_items(self):
        prior = self.data[RUN+"7"]
        row = self.rows[0]
        for target, changes in [
            (prior, dict(id=8, workflow_id=42, path="other", name="other", event="pull_request",
                         head_branch="dev", url=RUN+"8", workflow_url=ROOT, head_sha="b"*40)),
            (prior["repository"], dict(id=6, full_name="fork")),
            (prior["head_repository"], dict(id=6, full_name="fork")),
            (row["workflow_run"], dict(id=True, repository_id=5, head_repository_id=5,
                                       head_sha=None, head_branch="dev")),
            (row, dict(id=False, name="android-review-pr-490", expired=True, url=ROOT,
                       archive_download_url=ROOT, workflow_run=None,
                       created_at="2026-12-16T09:59:59Z", expires_at="2026-12-17T11:05:00Z"))
        ]:
            for key, value in changes.items():
                with self.subTest(key=key, value=value):
                    original = target[key]
                    target[key] = value
                    self.assertIs(self.decide(), UNKNOWN)
                    target[key] = original
        for key in ("created_at", "expires_at"):
            self.rows = [artifact(91)]
            self.rows[0][key] = "2026-12-16T11:00:00"
            self.assertIs(self.decide(), UNKNOWN)

    def test_shared_run_must_agree_including_current_attempt(self):
        self.rows.append(artifact(92))
        self.rows[-1]["workflow_run"]["head_sha"] = "b"*40
        self.assertIs(self.decide(), UNKNOWN)
        self.rows[-1]["workflow_run"]["id"] = 8
        self.assertIs(self.decide(), Decision.RESERVED)
        self.rows[-1]["workflow_run"]["head_sha"] = "a"*40
        self.assertIs(self.decide(), UNKNOWN)

    def test_expiry_margin(self):
        self.rows[0].update(created_at="2026-12-15T12:00:00Z",
                            expires_at="2026-12-16T12:05:00Z")
        self.assertIs(self.decide(pr_created_at=NOW-DAY), UNKNOWN)

    def test_changed_inventory(self):
        for replacement in ([], [artifact(92)], [artifact(91), artifact(92)]):
            def drift(url, count, body, link):
                if url == LIST+"1" and count == 2:
                    body.update(total_count=len(replacement), artifacts=replacement)
                return body, link
            self.assertIs(self.decide(drift), UNKNOWN)
        self.rows.clear()
        self.assertIs(self.decide(drift), UNKNOWN)

    def test_split_pages(self):
        self.rows = [artifact(i) for i in range(1, 22)]
        self.assertIs(self.decide(), Decision.RESERVED)
        for bad in (None, LIST.replace("49", "50")+"2", LIST.replace("github.com", "example.org")+"2"):
            def wrong(url, count, body, link):
                if url == LIST+"1":
                    link = f'<{bad}>; rel="next"' if bad else None
                return body, link
            self.assertIs(self.decide(wrong), UNKNOWN)
            self.assertEqual(self.calls[-1], LIST+"1")
        self.rows[-1] = self.rows[0]
        self.assertIs(self.decide(), UNKNOWN)
        self.rows[-1] = dict(artifact(21), expired=True)
        self.assertIs(self.decide(), UNKNOWN)

    def test_incomplete_empty_and_outage(self):
        self.rows.clear()
        def missing(url, count, body, link):
            if url == LIST+"1":
                body["total_count"] = 1
            return body, link
        self.assertIs(self.decide(missing), UNKNOWN)

        def outage(url, count, body, link):
            if url == LIST+"1" and count == 2:
                raise OSError("private diagnostic")
            return body, link
        output = io.StringIO()
        with redirect_stdout(output), redirect_stderr(output):
            self.assertIs(self.decide(outage), UNKNOWN)
        self.assertEqual(output.getvalue(), "")
        self.assertEqual(self.calls.count(LIST+"1"), 2)


if __name__ == "__main__":
    unittest.main()
