"""Small sandbox-only Stripe PaymentIntent client using the existing httpx dependency."""

import os
import re

import httpx
from fastapi import HTTPException


STRIPE_API_URL = "https://api.stripe.com/v1/payment_intents"
INTENT_ID_PATTERN = re.compile(r"pi_[A-Za-z0-9_]+")


def stripe_secret_key() -> str:
    key = os.getenv("STRIPE_SECRET_KEY", "").strip()
    if not key.startswith(("sk_test_", "rk_test_")):
        raise HTTPException(503, "Stripe sandbox is not configured")
    return key


def stripe_publishable_key() -> str | None:
    key = os.getenv("STRIPE_PUBLISHABLE_KEY", "").strip()
    if key and not key.startswith("pk_test_"):
        raise HTTPException(503, "Stripe sandbox publishable key is invalid")
    return key or None


def is_intent_id(value) -> bool:
    return isinstance(value, str) and INTENT_ID_PATTERN.fullmatch(value) is not None


def _request(method, url, *, data=None, idempotency_key=None):
    headers = {"Stripe-Version": "2026-12-16.endive"}
    if idempotency_key:
        headers["Idempotency-Key"] = idempotency_key
    try:
        with httpx.Client(
            auth=(stripe_secret_key(), ""),
            timeout=15.0,
            follow_redirects=False,
        ) as client:
            response = client.request(method, url, data=data, headers=headers)
            response.raise_for_status()
            payload = response.json()
    except httpx.RequestError:
        raise HTTPException(503, "Stripe sandbox is currently unavailable") from None
    except httpx.HTTPStatusError as exc:
        # Never return Stripe errors: they can contain sensitive request details.
        if exc.response.status_code in (409, 429) or exc.response.status_code >= 500:
            raise HTTPException(503, "Stripe sandbox is currently unavailable; retry") from None
        raise HTTPException(502, "Stripe sandbox rejected the request") from None
    except ValueError:
        raise HTTPException(502, "Invalid response from Stripe sandbox") from None

    if not isinstance(payload, dict) or payload.get("object") != "payment_intent":
        raise HTTPException(502, "Invalid response from Stripe sandbox")
    return payload


def create_intent(amount: int, reservation_id: str, application_id: str) -> dict:
    return _request(
        "POST",
        STRIPE_API_URL,
        idempotency_key=f"appraisal-{reservation_id}",
        data={
            "amount": amount,
            "currency": "eur",
            "allowed_payment_method_types[]": "card",
            "capture_method": "automatic",
            "metadata[application_id]": application_id,
            "metadata[appraisal_reservation]": reservation_id,
        },
    )


def retrieve_intent(intent_id: str) -> dict:
    if not is_intent_id(intent_id):
        raise HTTPException(409, "Invalid stored payment reference")
    return _request("GET", f"{STRIPE_API_URL}/{intent_id}")
