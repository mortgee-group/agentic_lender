"""WA-04. Operators must protect main and historical notifier code, keep one
serialized writer, ensure complete Actions visibility and externally verify
artifact retention >=7 days with no early deletion. Supply that minimum as
WHATSAPP_ANDROID_NOTIFY_RETENTION_DAYS. Set WHATSAPP_ANDROID_NOTIFY_ACTIVATION_UTC
to the rollout instant (YYYY-MM-DDTHH:MM:SSZ), advance on re-enable, never
backdate. Only then set WHATSAPP_ANDROID_NOTIFY_ENABLED to literal true.
Provision a trusted lowercase HTTPS DNS origin, API key and group for WAHA
default session. Verify sendText returns 200/201 JSON with a message id.
No settings discovery. Lost confirmations and failed sends consume reservations.
"""
import json
import os
import re
import signal
import sys
from datetime import datetime, timedelta, timezone
from decimal import Decimal
from http.client import HTTPSConnection
from pathlib import Path

import android_review_reservation as reservations
import load_android_review_evidence as evidence
from load_android_review_evidence import ROOT, _batch, _check, _int, _time
from notify_android_review import MAX_HORIZON, REPO, select_android_review

PREFIX = "WHATSAPP_ANDROID_NOTIFY_"
LIMIT = 4 * 1024 * 1024


def now():
    return datetime.now(timezone.utc)


def positive(value):
    _check(re.fullmatch("[1-9][0-9]{0,19}", value))
    return int(value)


def decode(raw):
    def unique(pairs):
        obj = dict(pairs)
        _check(len(obj) == len(pairs))
        return obj

    def invalid(_):
        raise ValueError

    # Preserve arbitrary finite decimal exponents without floating point overflow.
    _check(len(raw) <= LIMIT)
    return json.loads(raw.decode("utf8"), object_pairs_hook=unique,
                      parse_constant=invalid, parse_float=Decimal)


def timeout(*_):
    raise TimeoutError


def request(host, path, headers, body=None):
    # Linux runner, main thread. Include DNS, handshake and trickle reads.
    cap = LIMIT if body is None else 65536
    signal.signal(signal.SIGALRM, timeout)
    signal.alarm(15)
    try:
        conn = HTTPSConnection(host, timeout=10)
        try:
            conn.request("GET" if body is None else "POST", path, body, headers)
            with conn.getresponse() as response:
                _check(response.status in ((200,) if body is None else (200, 201)))
                size = response.getheader("Content-Length")
                encoding = response.getheader("Transfer-Encoding")
                _check(encoding is None or (size is None and encoding.lower() == "chunked"))
                if size is not None:
                    _check(re.fullmatch("[0-9]+", size) and int(size) <= cap)
                raw = response.read(cap + 1)
                _check(len(raw) <= cap and (size is None or len(raw) == int(size)))
                return decode(raw), response.getheader("Link")
        finally:
            conn.close()
    finally:
        signal.alarm(0)


def github(token):
    _check(re.fullmatch("[!-~]{1,4096}", token))

    def get(url):
        _check(url == ROOT or url.startswith(ROOT + "/"))
        return request("api.github.com", url.removeprefix("https://api.github.com"),
                       {"Authorization": "Bearer " + token, "User-Agent": "android-review",
                        "Accept": "application/vnd.github+json"})
    return get


def delivery(env, number):
    match = re.fullmatch(r"https://([a-z0-9.-]{1,253})(?::([1-9][0-9]{0,4}))?/?",
                         env["WAHA_URL"])
    _check(match)
    host, port = match.groups()
    labels = host.split(".")
    _check(len(labels) > 1 and re.fullmatch("[a-z]{2,63}", labels[-1])
           and all(re.fullmatch("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?", s) for s in labels))
    if port:
        _check(int(port) <= 65535 and port != "443")
        host += ":" + port
    key, group = env["WAHA_API_KEY"], env["WHATSAPP_GROUP_ID"]
    _check(re.fullmatch("[!-~]{1,512}", key)
           and re.fullmatch(r"[0-9]{1,32}(?:-[0-9]{1,32})?@g\.us", group))
    text = f"Please review PR #{_int(number)}\nhttps://github.com/{REPO}/pull/{number}"
    body = json.dumps(dict(session="default", chatId=group, text=text)).encode()
    return host, "/api/sendText", {"X-Api-Key": key, "Content-Type": "application/json"}, body


def trusted(env):
    sha = env["GITHUB_SHA"]
    _check(env["GITHUB_REF"] == "refs/heads/main" and env["GITHUB_REPOSITORY"] == REPO
           and env["GITHUB_REPOSITORY_ID"] == str(evidence.REPO_ID)
           and re.fullmatch("[0-9a-f]{40}", sha) and env["GITHUB_WORKFLOW_SHA"] == sha)
    event = env["GITHUB_EVENT_NAME"]
    _check(event in ("workflow_run", "schedule"))
    if event == "workflow_run":
        with open(env["GITHUB_EVENT_PATH"], "rb") as stream:
            payload = decode(stream.read(LIMIT + 1))
        run = payload["workflow_run"]
        for repo in (payload["repository"], run["repository"], run["head_repository"]):
            evidence._repo(repo)
        _check(payload["action"] == "completed" and run["status"] == "completed"
               and _int(run["workflow_id"]) == evidence.WORKFLOW
               and run["name"] == "Mobile CI and delivery"
               and run["path"] == ".github/workflows/mobile.yml"
               and run["event"] == "pull_request" and run["conclusion"] == "success")
    return dict(current_run_id=positive(env["GITHUB_RUN_ID"]), current_sha=sha)


def decision(get, env, context, bounds, number, created, uploaded=None):
    # Bind confirmation to both WA-03 inventories, including exact cardinality.
    caller = ROOT + "/actions/runs/" + str(context["current_run_id"])

    def checked(url):
        data, link = get(url)
        if url == caller:
            _check(data["event"] == env["GITHUB_EVENT_NAME"]
                   and _int(data["run_attempt"]) == positive(env["GITHUB_RUN_ATTEMPT"]))
        if uploaded is not None and url.startswith(ROOT + "/actions/artifacts?"):
            row, = data["artifacts"]
            run = row["workflow_run"]
            _check(_int(row["id"]) == uploaded and _int(run["id"]) == context["current_run_id"]
                   and run["head_sha"] == context["current_sha"]
                   and _time(row["expires_at"]) - _time(row["created_at"]) >= timedelta(days=7))
        return data, link

    result = reservations.check_reservation(checked, pr_number=number, pr_created_at=created,
                                            **context, **bounds)
    _check(result in (reservations.Decision.CLEAR, reservations.Decision.RESERVED))
    return result


def execute(mode, env):
    if env.get(PREFIX + "ENABLED") != "true":
        return 0
    activation = reservations._timestamp(env[PREFIX + "ACTIVATION_UTC"])
    days = positive(env[PREFIX + "RETENTION_DAYS"])
    _check(days >= 7 and mode in ("check", "send"))
    context = trusted(env)
    # The upload explicitly retains for seven days, even if the repository allows more.
    context["retention_minimum"] = timedelta(days=7)
    bounds = dict(now=now(), activation=activation, horizon=MAX_HORIZON)
    _check(activation <= bounds["now"])
    get = github(env["GITHUB_TOKEN"])
    path = Path(env["RUNNER_TEMP"]) / "android-review" / "reservation.txt"
    if mode == "send":
        record = re.fullmatch(rb"([1-9][0-9]{0,19}) ([0-9a-f]{40})\n", path.read_bytes())
        _check(record)
        number, sha = record.group(1).decode(), record.group(2).decode()
        number = positive(number)
        created = _time(env["PR_CREATED"])
        post = delivery(env, number)
        _check(decision(get, env, context, bounds, number, created,
                        positive(env["ARTIFACT_ID"])) is reservations.Decision.RESERVED)
        bounds["now"] = now()

    snapshot = evidence.load_android_review_evidence(get, **bounds)
    items = snapshot["prs"]["items"]
    if mode == "send":
        pr, = [p for p in items if p["number"] == number]
        bounds["now"] = now()
        _check(pr["created_at"] == created and select_android_review(
            snapshot["repository"], _batch([pr]), **bounds) == (number, sha))
        # No second POST from this workspace, including after an ambiguous reply.
        # A fresh Actions retry must pass the durable reservation lookup instead.
        with path.with_name("send-started").open("xb"):
            pass
        try:
            reply, link = request(*post)
            _check(link is None and isinstance(reply["id"], str)
                   and re.fullmatch("[!-~]{1,512}", reply["id"])
                   and "error" not in reply and reply.get("success", True) is True)
        except Exception:
            print("Delivery uncertain. Reservation retained.", file=sys.stderr)
            return 2
        return 0

    while candidate := select_android_review(**snapshot, **bounds):
        number, sha = candidate
        pr, = [p for p in items if p["number"] == number]
        created = pr["created_at"]
        if decision(get, env, context, bounds, number, created) is reservations.Decision.CLEAR:
            path.parent.mkdir(mode=0o700)
            with path.open("x") as stream:
                stream.write(f"{number} {sha}\n")
            with open(env["GITHUB_OUTPUT"], "a") as output:
                print("name=" + reservations.reservation_name(number), file=output)
                print("created=" + created.isoformat(), file=output)
            break
        items.remove(pr)
        snapshot["prs"] = _batch(items)
    return 0


def main():
    try:
        mode, = sys.argv[1:]
        keys = ["GITHUB_REF", "GITHUB_SHA", "GITHUB_WORKFLOW_SHA", "GITHUB_REPOSITORY",
                "GITHUB_REPOSITORY_ID", "GITHUB_EVENT_NAME", "GITHUB_EVENT_PATH",
                "GITHUB_RUN_ID", "GITHUB_RUN_ATTEMPT", "GITHUB_TOKEN", "RUNNER_TEMP",
                PREFIX + "ENABLED", PREFIX + "ACTIVATION_UTC", PREFIX + "RETENTION_DAYS"]
        if mode == "send":
            keys.extend(["ARTIFACT_ID", "PR_CREATED", "WAHA_URL", "WAHA_API_KEY",
                         "WHATSAPP_GROUP_ID"])
        else:
            keys.append("GITHUB_OUTPUT")
        env = {key: os.environ[key] for key in keys if key in os.environ}
        os.environ.clear()  # No inherited TLS overrides, key logging or proxies.
        return execute(mode, env)
    except Exception:
        print("Notifier validation failed.", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
