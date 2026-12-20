"""Offline tests for the HTTP boundary (no provider or ML dependency)."""
import json
import os
import unittest
from unittest.mock import patch

import httpx

from openrouter_valuation import (
    DEFAULT_MODEL, MAX_TOKENS, OpenRouterValuationError, configured_model,
    request_valuation, VALUATION_PROMPT,
)


FIGURES = dict(asking_price=350000, loan_amount=280000, predicted_value=320000,
               overvaluation_pct=9.38, ltv=87.5)
OUTPUT = dict(predicted_value=320000, overvaluation_pct=9.38, ltv=87.5,
              collateral_risk="Medium", notes="Review collateral.")
PROMPT = VALUATION_PROMPT.format(**FIGURES)


def reply(output=OUTPUT, status=200, finish="stop"):
    return httpx.Response(status, request=httpx.Request("POST", "https://openrouter.ai"),
                          json={"id": "test", "model": DEFAULT_MODEL, "choices": [
                              {"finish_reason": finish, "message": {"content": json.dumps(output)}}],
                              "usage": {"total_tokens": 123, "cost": 0}})


class OpenRouterTests(unittest.TestCase):
    @patch.dict(os.environ, {"OPENROUTER_API_KEY": "test-key"}, clear=True)
    @patch("openrouter_valuation.httpx.post", return_value=reply())
    def test_single_request_and_usage(self, post):
        output, evidence = request_valuation(PROMPT)
        self.assertEqual(output, OUTPUT)
        self.assertEqual(evidence["returned_model"], DEFAULT_MODEL)
        self.assertEqual(evidence["total_tokens"], 123)
        self.assertEqual(evidence["cost"], 0)
        post.assert_called_once()
        body = post.call_args.kwargs["json"]
        self.assertEqual(body["model"], DEFAULT_MODEL)
        self.assertEqual(body["max_tokens"], MAX_TOKENS)
        self.assertEqual(body["reasoning"], {"enabled": False})
        self.assertEqual(body["messages"], [{"role": "user", "content": PROMPT}])

    @patch.dict(os.environ, {}, clear=True)
    @patch("openrouter_valuation.httpx.post")
    def test_missing_key(self, post):
        with self.assertRaisesRegex(OpenRouterValuationError, "not set"):
            request_valuation(PROMPT)
        post.assert_not_called()

    @patch.dict(os.environ, {"OPENROUTER_MODEL": "openrouter/auto"}, clear=True)
    def test_paid_or_auto_model_rejected(self):
        with self.assertRaises(OpenRouterValuationError):
            configured_model()

    @patch.dict(os.environ, {"OPENROUTER_API_KEY": "test-key"}, clear=True)
    @patch("openrouter_valuation.httpx.post", return_value=reply(status=429))
    def test_quota_no_retry(self, post):
        with self.assertRaisesRegex(OpenRouterValuationError, "429"):
            request_valuation(PROMPT)
        post.assert_called_once()

    @patch.dict(os.environ, {"OPENROUTER_API_KEY": "test-key"}, clear=True)
    @patch("openrouter_valuation.httpx.post")
    def test_invalid_or_truncated_response(self, post):
        for response in [reply({"notes": "missing fields"}), reply(finish="length"),
                         reply(dict(OUTPUT, collateral_risk="unknown"))]:
            with self.subTest(response=response):
                post.return_value = response
                with self.assertRaises(OpenRouterValuationError):
                    request_valuation(PROMPT)

    @patch.dict(os.environ, {"OPENROUTER_API_KEY": "test-key"}, clear=True)
    @patch("openrouter_valuation.httpx.post")
    def test_reasoning_exhausts_budget(self, post):
        payload = reply(finish="length").json()
        payload["choices"][0]["message"]["content"] = None
        payload["usage"] = {"completion_tokens": MAX_TOKENS,
                            "completion_tokens_details": {"reasoning_tokens": MAX_TOKENS}}
        post.return_value = httpx.Response(200, json=payload,
                                           request=httpx.Request("POST", "https://openrouter.ai"))
        with self.assertRaisesRegex(OpenRouterValuationError, "512 reasoning / 512 completion"):
            request_valuation(PROMPT)
        post.assert_called_once()
