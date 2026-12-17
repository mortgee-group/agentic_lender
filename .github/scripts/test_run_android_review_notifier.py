"""Offline CLI integration. Only synthetic runner inputs and in-memory HTTPS."""
import io
import json
import tempfile
import unittest
from contextlib import redirect_stderr, redirect_stdout
from copy import deepcopy
from datetime import timedelta
from pathlib import Path
from unittest.mock import MagicMock, Mock, patch

import run_android_review_notifier as app
import test_android_review_reservation as ledger
import test_load_android_review_evidence as ci

LIST = ledger.LIST + "1"
CALLER = ledger.RUN + "8"


class NotifierTests(unittest.TestCase):
    def setUp(self):
        fixture = ci.EvidenceTests()
        fixture.setUp()
        self.data = fixture.data
        origin = ledger.ReservationTests()
        origin.setUp()
        self.data.update(origin.data)
        self.data[LIST] = dict(total_count=0, artifacts=[])
        self.data[ci.PR]["title"] = "untrusted @everyone"
        self.data[ci.PR]["body"] = "injection"
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.output = self.root / "output"
        self.file = self.root / "android-review/reservation.txt"
        self.event = self.root / "event"
        self.payload = dict(action="completed", repository=ledger.REPO,
                            workflow_run=deepcopy(self.data[ci.RUN]))
        self.env = dict(GITHUB_REPOSITORY=app.REPO, GITHUB_REPOSITORY_ID="1412320368",
                        GITHUB_REF="refs/heads/main", GITHUB_SHA="b"*40,
                        GITHUB_WORKFLOW_SHA="b"*40, GITHUB_RUN_ID="8", GITHUB_RUN_ATTEMPT="2",
                        GITHUB_EVENT_NAME="workflow_run", GITHUB_EVENT_PATH=str(self.event),
                        RUNNER_TEMP=str(self.root), GITHUB_OUTPUT=str(self.output),
                        GITHUB_TOKEN="mock-token", WHATSAPP_ANDROID_NOTIFY_ENABLED="true",
                        WHATSAPP_ANDROID_NOTIFY_ACTIVATION_UTC="2026-12-16T10:00:00Z",
                        WHATSAPP_ANDROID_NOTIFY_RETENTION_DAYS="7")
        self.final = dict(ARTIFACT_ID="91", WAHA_URL="https://chat.example/",
                          WAHA_API_KEY="mock-key", WHATSAPP_GROUP_ID="123-45@g.us")
        self.calls = []
        self.posts = []
        self.github_response = None
        self.status = 201
        self.reply = b'{"id":"sent"}'
        self.clock = ci.NOW

    def connection(self, host, timeout):
        conn = MagicMock()
        response = conn.getresponse.return_value.__enter__.return_value = Mock()
        response.getheader.return_value = None

        def request(method, path, body, headers):
            self.calls.append((method, host, path))
            if method == "GET":
                self.assertEqual(host, "api.github.com")
                self.assertIsNone(body)
                self.assertEqual(headers["Authorization"], "Bearer mock-token")
                response.status = 200
                value = self.data["https://" + host + path]
                response.read.return_value = json.dumps(value).encode()
                if self.github_response:
                    response.status, response.read.return_value = self.github_response
            else:
                self.posts.append((method, host, path, headers, json.loads(body)))
                response.status = self.status
                if isinstance(self.reply, Exception):
                    raise self.reply
                response.read.return_value = self.reply
        conn.request.side_effect = request
        return conn

    def invoke(self, mode="check", **changes):
        self.event.write_text(json.dumps(self.payload))
        env = {**self.env, **(self.final if mode == "send" else {}), **changes}
        log = io.StringIO()
        with (patch.object(app, "HTTPSConnection", self.connection),
              patch.object(app, "os", environ=env),
              patch.object(app, "signal"),
              patch.object(app.sys, "argv", ["runner", mode]),
              patch.object(app, "now", lambda: self.clock),
              redirect_stdout(log), redirect_stderr(log)):
            result = app.main()
        self.assertIn(log.getvalue(), ("", "Notifier validation failed.\n",
                                      "Delivery uncertain. Reservation retained.\n"))
        return result

    def upload(self):
        self.assertEqual(self.invoke(), 0)
        self.assertEqual(self.file.read_text(), f"49 {ci.HEAD}\n")
        self.assertEqual(list(self.file.parent.iterdir()), [self.file])
        self.assertTrue(all(m == "GET" for m, *_ in self.calls))
        self.assertEqual(self.calls[-1][-1], LIST.removeprefix("https://api.github.com"))
        name, created = self.output.read_text().splitlines()
        self.assertEqual(name, "name=android-review-pr-49")
        self.final["PR_CREATED"] = created.split("=", 1)[1]
        row = ledger.artifact(91)
        row.update(created_at="2026-12-16T12:00:00Z", expires_at="2026-12-23T12:00:00Z")
        row["workflow_run"].update(id=8, head_sha="b"*40)
        self.data[LIST].update(total_count=1, artifacts=[row])
        return row

    def test_ready_then_green(self):
        self.data[ci.RUN]["conclusion"] = "failure"
        self.assertEqual(self.invoke(), 0)
        self.assertFalse(self.output.exists())
        self.data[ci.RUN]["conclusion"] = "success"
        self.upload()
        self.assertEqual(self.invoke("send"), 0)
        self.assertEqual(self.posts, [("POST", "chat.example", "/api/sendText",
            {"Content-Type": "application/json", "X-Api-Key": "mock-key"},
            {"session": "default", "chatId": "123-45@g.us",
             "text": "Please review PR #49\nhttps://github.com/mortgee-group/agentic_lender/pull/49"})])
        self.assertEqual(self.calls[-1][0], "POST")
        self.assertEqual(self.invoke(), 0)
        self.assertEqual(len(self.posts), 1)

    def test_green_then_ready(self):
        self.data[ci.PULLS][0]["draft"] = True
        self.assertEqual(self.invoke(), 0)
        self.assertFalse(self.output.exists())
        self.data[ci.PULLS][0]["draft"] = False
        self.env["GITHUB_EVENT_NAME"] = self.data[CALLER]["event"] = "schedule"
        self.upload()
        self.assertEqual(self.invoke("send"), 0)
        self.assertEqual(len(self.posts), 1)

    def test_gates(self):
        for value in ("", "True", "true ", "false"):
            self.assertEqual(self.invoke(WHATSAPP_ANDROID_NOTIFY_ENABLED=value), 0)
        for key, values in [
            ("WHATSAPP_ANDROID_NOTIFY_ACTIVATION_UTC", ["", "2026-12-16T10:00:00+00:00",
                                                       "2026-12-16T10:00:00.0Z", "2026-12-32T00:00:00Z"]),
            ("WHATSAPP_ANDROID_NOTIFY_RETENTION_DAYS", ["", "6", "7.0", "07", "+7"]),
            ("GITHUB_REF", ["main", "refs/heads/Main"]), ("GITHUB_WORKFLOW_SHA", [ci.HEAD]),
            ("GITHUB_EVENT_NAME", ["workflow_dispatch"])]:
            for value in values:
                self.assertEqual(self.invoke(**{key: value}), 1)
        for key, value in (("workflow_id", 1), ("event", "push"), ("conclusion", "failure"),
                           ("repository", {"id": 1}), ("head_repository", {"id": 2})):
            with patch.dict(self.payload["workflow_run"], {key: value}):
                self.assertEqual(self.invoke(), 1)
        self.assertFalse(self.calls)

    def test_github_fails_closed_without_retry(self):
        for response in [(307, b'{}'), (403, b'mock-token'), (200, b'{"a":1,"a":2}'),
                         (200, b'{"a":NaN}'), (200, b'\xff'), (200, b' ' * (app.LIMIT+1))]:
            self.github_response = response
            self.calls.clear()
            self.assertEqual(self.invoke(), 1)
            self.assertEqual(len(self.calls), 1)
            self.assertFalse(self.output.exists())
        with self.assertRaises(ValueError):
            app.github("mock-token")("https://api.github.com.evil.example/")
        self.assertEqual(len(self.calls), 1)

    def test_old_replay(self):
        self.assertEqual(self.invoke(WHATSAPP_ANDROID_NOTIFY_ACTIVATION_UTC="2026-12-16T11:00:01Z"), 0)
        self.clock += timedelta(days=2)
        self.assertEqual(self.invoke(), 0)
        self.assertFalse(self.file.exists())

    def test_reservation_proof(self):
        row = self.upload()
        for target, changes in [
            (row, dict(id=90)), (row, dict(expires_at="2026-12-23T11:59:59Z")),
            (row["workflow_run"], dict(head_sha=ci.HEAD)), (row["workflow_run"], dict(id=7)),
            (self.data[CALLER], dict(path="other")), (self.data[CALLER], dict(run_attempt=3)),
            (self.data[LIST], dict(total_count=0, artifacts=[])),
            (self.data[LIST], dict(total_count=2, artifacts=[row, dict(row, id=92)]))]:
            with patch.dict(target, changes):
                self.assertEqual(self.invoke("send"), 1)
        self.assertFalse(self.posts)

    def test_final_refresh(self):
        self.upload()
        for target, changes in [(self.data[ci.RUN], dict(conclusion="failure")),
                                (self.data[ci.PULLS][0], dict(draft=True))]:
            with patch.dict(target, changes):
                self.assertEqual(self.invoke("send"), 1)
        self.clock += timedelta(days=1)
        self.assertEqual(self.invoke("send"), 1)
        self.clock = ci.NOW
        self.data = {k.replace(ci.HEAD, ci.BASE): json.loads(json.dumps(v).replace(ci.HEAD, ci.BASE))
                     for k, v in self.data.items()}
        self.assertEqual(self.invoke("send"), 1)
        self.assertFalse(self.posts)

    def test_timeout_consumes_reservation(self):
        self.upload()
        self.reply = TimeoutError("mock-key mock-token")
        self.assertEqual(self.invoke("send"), 2)
        self.assertEqual(self.invoke("send"), 1)
        self.assertEqual(self.invoke(), 0)
        self.assertEqual(len(self.posts), 1)

    def test_transport(self):
        self.upload()
        for url in ("http://chat.example", "https://user@chat.example", "https://chat.example/path",
                    "https://chat.example?", "https://chat.example#", "https://chat.example//",
                    "https://chat.example\n", "https://chat.example\\@bad.example"):
            self.assertEqual(self.invoke("send", WAHA_URL=url), 1)
        for key in ("WAHA_API_KEY", "WHATSAPP_GROUP_ID"):
            for value in ("", "x"*600, "123@g.us\r\nX: bad"):
                self.assertEqual(self.invoke("send", **{key: value}), 1)
        self.assertFalse(self.posts)
        for status, body in [(302, self.reply), (500, self.reply), (202, self.reply),
                             (200, b'{}'), (200, b'{"id":"x","id":"y"}'),
                             (200, b'{"id":NaN}'), (200, b'x'*65537)]:
            self.status, self.reply = status, body
            self.posts.clear()
            (self.file.parent / "send-started").unlink(missing_ok=True)
            self.assertEqual(self.invoke("send"), 2)
            self.assertEqual(len(self.posts), 1)

    def test_reserved_lower_only(self):
        self.upload()
        self.file.unlink()
        self.file.parent.rmdir()
        more = {k.replace(ci.HEAD, ci.BASE).replace("/pulls/49", "/pulls/50")
                .replace("49762787734", "50000"):
                json.loads(json.dumps(v).replace(ci.HEAD, ci.BASE).replace("/pull/49", "/pull/50")
                           .replace("49762787734", "50000").replace("5861704367", "50001")
                           .replace('"number": 49', '"number": 50'))
                for k, v in self.data.items() if k in (ci.PR, ci.FILES, ci.RUN, ci.RUNS, ci.JOBS)}
        self.data.update(more)
        self.data[ci.PULLS].append(more[ci.PR[:-2]+"50"])
        self.data[LIST.replace("pr-49", "pr-50")] = dict(total_count=0, artifacts=[])
        with patch.dict(self.data[LIST], total_count=2):
            self.assertEqual(self.invoke(), 1)
            self.assertFalse(self.file.exists())
        self.assertEqual(self.invoke(), 0)
        self.assertEqual(self.file.read_text(), f"50 {ci.BASE}\n")


if __name__ == "__main__":
    unittest.main()
