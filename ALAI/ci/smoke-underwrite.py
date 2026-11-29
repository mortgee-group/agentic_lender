#!/usr/bin/env python3
"""Stdlib HTTP smoke check for AL-AI live underwriting endpoint."""

import json
import math
import socket
import sys
import time
import urllib.error
import urllib.request

REQUEST_TIMEOUT_SECONDS = 235.0

SYNTHETIC_REQUEST = {
    "applicationId": "STAGING-SYNTHETIC",
    "householdAnnualGrossIncome": 95000,
    "existingDebtLiabilities": 12000,
    "deposit": 80000,
    "requestedMortgageTerm": 30,
    "sellerAskingPrice": 520000,
    "requestedLoanAmount": 440000,
    "property": {
        "county": "Dublin",
        "floor_area": 110,
        "bedrooms": 3,
        "bathrooms": 2,
        "year_built": 2005,
        "property_type": "DETACHED",
        "ber_rating": "B2",
    },
}

ALLOWED_DECISIONS = ("APPROVE", "CONDITIONALLY APPROVE", "DECLINE")


class _NoRedirectHandler(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def _fail(status: object, elapsed: float) -> None:
    print(f"underwrite: FAIL (status={status} elapsed={elapsed:.2f}s)")
    sys.exit(1)


def _is_timeout(exc: BaseException) -> bool:
    if isinstance(exc, (TimeoutError, socket.timeout)):
        return True
    if isinstance(exc, urllib.error.URLError) and isinstance(
        exc.reason, (TimeoutError, socket.timeout)
    ):
        return True
    return False


def main() -> None:
    if len(sys.argv) != 2 or not sys.argv[1].strip():
        _fail("usage", 0.0)

    candidate_url = sys.argv[1].strip().rstrip("/")
    if not candidate_url.startswith(("http://", "https://")):
        _fail("usage", 0.0)

    url = candidate_url.rstrip("/") + "/api/v1/ai/underwrite"
    body = json.dumps(SYNTHETIC_REQUEST).encode("utf-8")
    req = urllib.request.Request(
        url,
        data=body,
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    opener = urllib.request.build_opener(_NoRedirectHandler())

    start = time.monotonic()
    try:
        with opener.open(req, timeout=REQUEST_TIMEOUT_SECONDS) as resp:
            status_code = resp.getcode()
            raw_body = resp.read().decode("utf-8", errors="replace")
    except urllib.error.HTTPError as exc:
        elapsed = time.monotonic() - start
        _fail(exc.code, elapsed)
    except Exception as exc:
        elapsed = time.monotonic() - start
        _fail("timeout" if _is_timeout(exc) else "error", elapsed)

    elapsed = time.monotonic() - start

    if status_code != 200:
        _fail(status_code, elapsed)

    try:
        payload = json.loads(raw_body)
    except ValueError:
        _fail(status_code, elapsed)

    if not isinstance(payload, dict):
        _fail(status_code, elapsed)

    if payload.get("applicationId") != SYNTHETIC_REQUEST["applicationId"]:
        _fail(status_code, elapsed)

    if payload.get("decision") not in ALLOWED_DECISIONS:
        _fail(status_code, elapsed)

    risk_rating = payload.get("risk_rating")
    if (
        isinstance(risk_rating, bool)
        or not isinstance(risk_rating, int)
        or not (1 <= risk_rating <= 5)
    ):
        _fail(status_code, elapsed)

    credit_memo = payload.get("credit_memo")
    if not isinstance(credit_memo, str) or not credit_memo.strip():
        _fail(status_code, elapsed)

    if payload.get("lifecycleStatus") != "AI_DELIBERATED":
        _fail(status_code, elapsed)

    agent_outputs = payload.get("agent_outputs")
    if not isinstance(agent_outputs, dict):
        _fail(status_code, elapsed)

    valuation = agent_outputs.get("valuation")
    if not isinstance(valuation, dict):
        _fail(status_code, elapsed)

    predicted_value = valuation.get("predicted_value")
    if (
        isinstance(predicted_value, bool)
        or not isinstance(predicted_value, (int, float))
        or not math.isfinite(float(predicted_value))
        or float(predicted_value) <= 0.0
    ):
        _fail(status_code, elapsed)

    affordability = agent_outputs.get("affordability")
    if not isinstance(affordability, dict) or not affordability:
        _fail(status_code, elapsed)

    market_research = agent_outputs.get("market_research")
    if not isinstance(market_research, dict) or not market_research:
        _fail(status_code, elapsed)

    print(f"underwrite: PASS (status={status_code} elapsed={elapsed:.2f}s)")


if __name__ == "__main__":
    main()
