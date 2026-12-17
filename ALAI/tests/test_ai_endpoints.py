# tests/test_ai_endpoints.py
import json
from unittest.mock import patch, MagicMock
import pytest
from fastapi.testclient import TestClient

from app.main import app
from ai.models import UnderwritingDecision, ValuationOutput


@pytest.fixture(scope="module")
def client():
    return TestClient(app)


@patch("app.main.httpx.AsyncClient.get")
def test_ai_health_structure(probe, client):
    probe.return_value.status_code = 200
    resp = client.get("/api/v1/health")
    assert resp.status_code == 200
    body = resp.json()
    assert body["status"] == "ok"
    probe.assert_awaited_once_with("http://localhost:11434/api/tags", timeout=3.0)
    assert body["ollama_reachable"] is True
    assert "groq_key_set" in body
    assert isinstance(body["groq_key_set"], bool)


def test_underwrite_rejects_bad_input(client):
    resp = client.post("/api/v1/ai/underwrite", json={"applicationId": "x"})
    assert resp.status_code == 422


@pytest.mark.parametrize("valuation_format", ["raw", "fenced", "typed", "invalid", "incomplete", "mismatched_fence"])
@patch("app.main.get_ecb_main_refinancing_rate", return_value=2.65)
@patch("ai.tools.valuation_lookup._rf_model.predict", return_value=[500000])
@patch("app.main.ALCrew")
def test_underwrite_returns_response(mock_crew_cls, predict, _rate, client, sample_underwrite_inputs, valuation_format):
    """Mock the crew so we test endpoint wiring, not LLM latency."""
    fake_decision = UnderwritingDecision(
        decision="DECLINE",
        rationale="LTI exceeds regulatory cap",
        ltv=86.36,
        dti=45.06,
        risk_rating=4,
        conditions=["Increase deposit to €187,500"],
        credit_memo="Mocked credit memo",
    )

    # Three mocked TaskOutputs with .pydantic objects
    task0 = MagicMock()
    task0.pydantic = MagicMock()
    task0.pydantic.model_dump.return_value = {"dti": 45.06, "affordability_verdict": "Fail"}

    task1 = MagicMock()
    task1.pydantic = None

    expected_valuation = {
        "predicted_value": 385000,
        "overvaluation_pct": -9.09,
        "ltv": 86.36,
        "collateral_risk": "Low",
        "notes": "Mock valuation result"
    }
    task1.raw = json.dumps(expected_valuation)
    if valuation_format == "fenced":
        task1.raw = f"  ```json\n{task1.raw}\n```  "
    elif valuation_format == "incomplete":
        task1.raw = json.dumps({"notes": "No figures", "collateral_risk": "Low"})
    elif valuation_format == "mismatched_fence":
        task1.raw = f"````json\n{task1.raw}\n```"
    elif valuation_format in ("typed", "invalid"):
        task1.raw = "bogus"
        if valuation_format == "typed":
            task1.pydantic = ValuationOutput(**expected_valuation)

    task2 = MagicMock()
    task2.pydantic = MagicMock()
    task2.pydantic.model_dump.return_value = {"ecb_rate": 3.75, "summary": "..."}

    mock_result = MagicMock()
    mock_result.pydantic = fake_decision
    mock_result.tasks_output = [task0, task1, task2]
    mock_result.__str__.return_value = "Mocked credit memo"

    mock_crew = mock_crew_cls.return_value.crew.return_value
    mock_crew.kickoff.return_value = mock_result

    resp = client.post("/api/v1/ai/underwrite", json=sample_underwrite_inputs)
    predict.assert_called_once()
    assert predict.call_args.args[0].iloc[0]["property_type"] == "Detached"
    expected_valuation.update(predicted_value=500000, overvaluation_pct=4, ltv=88)
    if valuation_format in ("invalid", "incomplete", "mismatched_fence"):
        assert resp.status_code == 422
        assert "Invalid valuation agent output" in resp.json()["detail"]
        return

    assert resp.status_code == 200
    body = resp.json()
    assert body["applicationId"] == "APP-001"
    assert body["borrowerId"] == "firebase_uid_123"
    assert body["decision"] == "DECLINE"
    assert body["ltv"] == body["estimatedLTV"] == 88
    assert body["dti"] == 45.06
    assert body["risk_rating"] == 4
    assert body["conditions"] == ["Increase deposit to €187,500"]
    assert body["approvalLikelihood"] == "Low"
    assert body["riskTier"] == "Tier 4"
    assert body["lifecycleStatus"] == "AI_DELIBERATED"
    assert set(body["agent_outputs"].keys()) == {"affordability", "valuation", "market_research"}
    assert body["agent_outputs"]["valuation"] == expected_valuation
    mock_crew.kickoff.assert_called_once()


def test_stress_test_runs(client, sample_property):
    payload = {
        "rate_shock_bps": 200,
        "property_drop_pct": 10,
        "applications": [
            {
                "applicationId": "APP-001",
                "householdAnnualGrossIncome": 95000,
                "existingDebtLiabilities": 12000,
                "deposit": 80000,
                "requestedMortgageTerm": 30,
                "sellerAskingPrice": 520000,
                "current_rate_pct": 3.75,
                "property": sample_property,
            }
        ],
    }
    resp = client.post("/api/v1/ai/stress-test", json=payload)
    assert resp.status_code == 200
    body = resp.json()
    assert body["summary"]["total"] == 1
    assert len(body["results"]) == 1
    assert body["results"][0]["verdict"] in ("AFFORDABLE", "MARGINAL", "UNAFFORDABLE")