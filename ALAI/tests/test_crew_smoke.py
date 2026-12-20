# tests/test_crew_smoke.py
import json
from unittest.mock import Mock, patch

import pytest
from crewai import Agent, BaseLLM
from ai.models import ValuationOutput
from ai import ALCrew
from ai.crew import run_underwriting


@pytest.mark.timeout(240)
@pytest.mark.slow
@pytest.mark.live_provider
def test_crew_runs_end_to_end(crew_inputs):
    crew = ALCrew().crew()
    result = run_underwriting(crew, crew_inputs)
    assert result is not None
    text = str(result).lower()
    assert any(kw in text for kw in ["approve", "decline", "conditional"])


def test_verified_valuation_reaches_strategist_without_tools(crew_inputs, monkeypatch):
    monkeypatch.setenv("VALUATION_LLM_PROVIDER", "groq")
    class OfflineLLM(BaseLLM):
        def call(self, *args, **kwargs):
            pytest.fail("Unexpected provider call")

    with (
        patch("ai.crew.get_cloud_llm_groq", return_value=OfflineLLM(model="offline")),
        patch("ai.crew.get_local_llm", return_value=OfflineLLM(model="offline")),
    ):
        crew = ALCrew().crew()
    valuation = crew.tasks[1]
    assert not valuation.tools and not valuation.agent.tools
    assert valuation.output_pydantic is ValuationOutput

    replies = [
        dict(dti=40, stress_tested_repayment=2000, max_borrowing_capacity=330000,
             affordability_verdict="Fail", notes="Income limit"),
        dict(predicted_value=1, overvaluation_pct=2, ltv=3, collateral_risk="High", notes="Review"),
        dict(ecb_rate=2.65, summary="Offline"),
        dict(decision="DECLINE", rationale="Income limit", ltv=3, dti=40,
             risk_rating=4, conditions=[], credit_memo="Offline"),
    ]
    with patch("ai.tools.valuation_lookup._rf_model.predict", return_value=[500000]), \
         patch.object(Agent, "execute_task", side_effect=list(map(json.dumps, replies))) as execute:
        result = run_underwriting(crew, crew_inputs)

    assert len(result.tasks_output) == 4
    expected = dict(replies[1], predicted_value=500000, overvaluation_pct=4, ltv=88)
    assert "500000" in valuation.description
    assert result.tasks_output[1].pydantic == ValuationOutput(**expected)
    assert json.loads(result.tasks_output[1].raw) == expected
    assert result.tasks_output[1].raw in execute.call_args.kwargs["context"]

@pytest.mark.parametrize("prediction", [0, -1, float("nan"), float("inf")])
def test_invalid_rf_stops_before_kickoff(crew_inputs, prediction):
    crew = Mock()
    with patch("ai.tools.valuation_lookup._rf_model.predict", return_value=[prediction]):
        with pytest.raises(ValueError, match="Invalid RF valuation"):
            run_underwriting(crew, crew_inputs)
    crew.kickoff.assert_not_called()



def test_openrouter_valuation_isolates_context(crew_inputs, monkeypatch):
    from ai.crew import IsolatedValuationAgent, OpenRouterValuationLLM
    from openrouter_valuation import DEFAULT_MODEL

    monkeypatch.setenv("VALUATION_LLM_PROVIDER", "openrouter")
    monkeypatch.setenv("OPENROUTER_MODEL", DEFAULT_MODEL)

    class OfflineLLM(BaseLLM):
        def call(self, *args, **kwargs):
            pytest.fail("Unexpected provider call")

    with (
        patch("ai.crew.get_cloud_llm_groq", return_value=OfflineLLM(model="offline")),
        patch("ai.crew.get_local_llm", return_value=OfflineLLM(model="offline")),
    ):
        crew = ALCrew().crew()
    task = crew.tasks[1]
    assert isinstance(task.agent, IsolatedValuationAgent)
    assert isinstance(task.agent.llm, OpenRouterValuationLLM)
    assert task.output_pydantic is ValuationOutput
    task.description = task.description.format(**crew_inputs, predicted_value=500000,
                                               overvaluation_pct=4, ltv=88)
    output = dict(predicted_value=500000, overvaluation_pct=4, ltv=88,
                  collateral_risk="Medium", notes="Review")
    with patch("ai.crew.request_valuation", return_value=(output, {})) as request:
        result = task.agent.execute_task(task, context="PRIVATE BORROWER CONTEXT")
    assert json.loads(result) == output
    request.assert_called_once()
    prompt, model = request.call_args.args
    assert model == DEFAULT_MODEL
    assert "PRIVATE BORROWER CONTEXT" not in prompt
    assert str(crew_inputs["income"]) not in prompt
    assert "500000" in prompt
