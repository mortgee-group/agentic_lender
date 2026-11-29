#!/usr/bin/env python3
"""Stdlib HTTP smoke check for AL-AI health and KNN/RF ML prediction endpoints."""

import json
import math
import sys
import time
import urllib.error
import urllib.request

HEALTH_TIMEOUT_SECONDS = 120.0
POLL_INTERVAL_SECONDS = 2.0
REQUEST_TIMEOUT_SECONDS = 5.0

SAMPLE_PROPERTY = {
    "county": "Dublin",
    "floor_area": 110,
    "bedrooms": 3,
    "bathrooms": 2,
    "year_built": 2005,
    "property_type": "DETACHED",
    "ber_rating": "B2",
}


def _fail(check: str, reason: str) -> None:
    print(f"{check}: FAIL ({reason})")
    sys.exit(1)


def _poll_health(origin: str) -> None:
    url = f"{origin}/api/v1/health"
    deadline = time.monotonic() + HEALTH_TIMEOUT_SECONDS
    last_error = "timeout"

    while True:
        req = urllib.request.Request(url, method="GET")
        try:
            with urllib.request.urlopen(req, timeout=REQUEST_TIMEOUT_SECONDS) as resp:
                status_code = resp.getcode()
                raw_body = resp.read().decode("utf-8", errors="replace")
            if status_code == 200:
                try:
                    payload = json.loads(raw_body)
                except ValueError as exc:
                    last_error = f"invalid JSON ({exc})"
                else:
                    if isinstance(payload, dict) and payload.get("status") == "ok":
                        print("health: PASS (status=ok)")
                        return
                    last_error = f"unexpected status field: {payload!r}"
            else:
                last_error = f"HTTP {status_code}"
        except urllib.error.HTTPError as exc:
            last_error = f"HTTP {exc.code}"
        except Exception as exc:
            last_error = str(exc)

        remaining = deadline - time.monotonic()
        if remaining <= 0:
            _fail("health", last_error)
        time.sleep(min(POLL_INTERVAL_SECONDS, remaining))


def _check_prediction(origin: str, expected_model: str) -> None:
    url = f"{origin}/api/v1/ml/predict/{expected_model}"
    body = json.dumps(SAMPLE_PROPERTY).encode("utf-8")
    req = urllib.request.Request(
        url,
        data=body,
        headers={"Content-Type": "application/json"},
        method="POST",
    )

    try:
        with urllib.request.urlopen(req, timeout=REQUEST_TIMEOUT_SECONDS) as resp:
            status_code = resp.getcode()
            raw_body = resp.read().decode("utf-8", errors="replace")
    except urllib.error.HTTPError as exc:
        _fail(expected_model, f"HTTP {exc.code}")
    except Exception as exc:
        _fail(expected_model, str(exc))

    if status_code != 200:
        _fail(expected_model, f"HTTP {status_code}")

    try:
        payload = json.loads(raw_body)
    except ValueError as exc:
        _fail(expected_model, f"invalid JSON ({exc})")

    if not isinstance(payload, dict):
        _fail(expected_model, "response is not a JSON object")

    if payload.get("model") != expected_model:
        _fail(expected_model, f"expected model={expected_model!r}, got {payload.get('model')!r}")

    pred = payload.get("prediction")
    if isinstance(pred, bool) or not isinstance(pred, (int, float)):
        _fail(expected_model, f"non-numeric prediction: {pred!r}")

    pred_float = float(pred)
    if not math.isfinite(pred_float) or pred_float <= 0.0:
        _fail(expected_model, f"prediction not finite positive: {pred!r}")

    print(f"{expected_model}: PASS (model={expected_model} prediction={pred_float:.2f})")


def main() -> None:
    if len(sys.argv) != 2 or not sys.argv[1].strip():
        _fail("usage", "expected single origin argument")

    origin = sys.argv[1].strip().rstrip("/")
    if not origin.startswith(("http://", "https://")):
        _fail("usage", f"invalid origin: {origin!r}")

    _poll_health(origin)
    _check_prediction(origin, "knn")
    _check_prediction(origin, "rf")


if __name__ == "__main__":
    main()
