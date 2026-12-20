"""Single-request OpenRouter experiment; use synthetic data only."""
import json
import logging
import math
import os
import re

import httpx
from dotenv import load_dotenv

DEFAULT_MODEL = "nvidia/nemotron-3.5-lightning:free"
ENDPOINT = "https://openrouter.ai/api/v1/chat/completions"
MAX_TOKENS = 512
VALUATION_PROMPT = (
    "Assess collateral risk using these already calculated figures in EUR or percent. "
    "Asking price: {asking_price}; requested loan: {loan_amount}; "
    "predicted_value: {predicted_value}; overvaluation_pct: {overvaluation_pct}; "
    "ltv: {ltv}. Return ONLY a JSON object with exactly these five fields: "
    "predicted_value (number), overvaluation_pct (number), ltv (number), "
    "collateral_risk (Low, Medium or High), notes (one short sentence). "
    "Copy the three calculated figures exactly; do not recalculate them. "
    "This is a prototype collateral assessment, not a lending decision."
)


class OpenRouterValuationError(RuntimeError):
    """Sanitized failure; never expose keys or upstream response bodies."""


def configured_model():
    model = os.getenv("OPENROUTER_MODEL", DEFAULT_MODEL).strip()
    if not re.fullmatch(r"[a-zA-Z0-9._-]+/[a-zA-Z0-9._-]+:free", model):
        raise OpenRouterValuationError("OPENROUTER_MODEL must be a named :free model")
    return model


def request_valuation(prompt, model=None):
    """Send only the supplied collateral prompt; one HTTP attempt, no fallback."""
    model = model or configured_model()
    if not re.fullmatch(r"[a-zA-Z0-9._-]+/[a-zA-Z0-9._-]+:free", model):
        raise OpenRouterValuationError("OpenRouter valuation requires a named :free model")
    key = os.getenv("OPENROUTER_API_KEY", "").strip()
    if not key:
        raise OpenRouterValuationError("OPENROUTER_API_KEY is not set")
    try:
        response = httpx.post(
            ENDPOINT,
            headers={"Authorization": f"Bearer {key}"},
            json={
                "model": model,
                "messages": [{"role": "user", "content": prompt}],
                "max_tokens": MAX_TOKENS,
                "reasoning": {"enabled": False},
                "temperature": 0.1,
            },
            timeout=45.0,
        )
        response.raise_for_status()
    except httpx.HTTPStatusError as exc:
        status = exc.response.status_code
        raise OpenRouterValuationError(f"OpenRouter valuation HTTP {status}") from None
    except httpx.HTTPError:
        raise OpenRouterValuationError("OpenRouter valuation request failed") from None

    try:
        payload = response.json()
        choice = payload["choices"][0]
        if choice.get("finish_reason") == "length":
            # A reasoning model can consume the whole completion budget without
            # emitting any JSON. Report only numerical metadata, not content.
            usage = payload.get("usage") or {}
            reasoning = (usage.get("completion_tokens_details") or {}).get("reasoning_tokens")
            completion = usage.get("completion_tokens")
            if type(reasoning) is int and type(completion) is int:
                raise OpenRouterValuationError(
                    f"OpenRouter valuation hit the token limit "
                    f"({reasoning} reasoning / {completion} completion tokens)"
                )
            raise OpenRouterValuationError("OpenRouter valuation hit the token limit")
        content = choice["message"]["content"].strip()
        fence = re.fullmatch(r"```(?:json)?\s*(.*?)\s*```", content, re.I | re.S)
        output = json.loads(fence.group(1) if fence else content)
        expected = {"predicted_value", "overvaluation_pct", "ltv", "collateral_risk", "notes"}
        if not isinstance(output, dict) or set(output) != expected:
            raise ValueError("fields")
        for field in ("predicted_value", "overvaluation_pct", "ltv"):
            value = output[field]
            if isinstance(value, bool) or not isinstance(value, (int, float)) or not math.isfinite(value):
                raise ValueError("numeric")
        if output["collateral_risk"] not in ("Low", "Medium", "High"):
            raise ValueError("risk")
        if not isinstance(output["notes"], str) or not output["notes"].strip():
            raise ValueError("notes")
        usage = payload.get("usage") or {}
        evidence = {
            "provider": "openrouter",
            "requested_model": model,
            "returned_model": payload["model"],
            "request_id": payload.get("id"),
            "prompt_tokens": usage.get("prompt_tokens"),
            "completion_tokens": usage.get("completion_tokens"),
            "total_tokens": usage.get("total_tokens"),
            "reasoning_tokens": (usage.get("completion_tokens_details") or {}).get("reasoning_tokens"),
            "cost": usage.get("cost"),
        }
        if evidence["returned_model"] != model and evidence["returned_model"] != model.removesuffix(":free"):
            raise ValueError("unexpected model")
    except (ValueError, KeyError, TypeError, IndexError, AttributeError, OverflowError):
        raise OpenRouterValuationError("OpenRouter returned invalid or incomplete valuation JSON") from None
    logging.getLogger("uvicorn.error").info("OpenRouter valuation evidence: %s", evidence)
    return output, evidence


def smoke_test():
    """Standalone synthetic request; no Groq, Ollama or trained model required."""
    load_dotenv(".env")
    figures = {"asking_price": 350000, "loan_amount": 280000,
               "predicted_value": 320000, "overvaluation_pct": 9.38, "ltv": 87.5}
    output, evidence = request_valuation(VALUATION_PROMPT.format(**figures))
    for field in ("predicted_value", "overvaluation_pct", "ltv"):
        if output[field] != figures[field]:
            raise OpenRouterValuationError(f"Model did not preserve {field}")
    print(json.dumps({"valuation": output, "evidence": evidence}, indent=2))


if __name__ == "__main__":
    smoke_test()
