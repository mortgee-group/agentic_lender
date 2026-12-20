# ai/crew.py
import math
import os
import json
import re

from crewai import Agent, BaseLLM, Crew, Process, Task
from crewai.project import CrewBase, agent, crew, task

from ai.llms import get_cloud_llm_groq, get_local_llm
from ai.tools import ValuationLookupTool
from ai.models import UnderwritingDecision, AffordabilityOutput, ValuationOutput, MarketResearchOutput

from openrouter_valuation import configured_model, request_valuation, VALUATION_PROMPT


class OpenRouterValuationLLM(BaseLLM):
    """CrewAI adapter for the bounded synthetic-data valuation experiment."""

    def call(self, messages, *args, **kwargs):
        if not isinstance(messages, str):
            raise ValueError("OpenRouter valuation requires an isolated collateral prompt")
        output, _ = request_valuation(messages, self.model)
        return json.dumps(output)


class IsolatedValuationAgent(Agent):
    def execute_task(self, task, context=None, tools=None):
        # Never pass accumulated context (e.g. affordability or borrower data).
        # The task template contains only already calculated numeric figures.
        return self.llm.call(task.description)


@CrewBase
class ALCrew:
    """AL-AI Engine: Agentic Lender underwriting committee."""

    agents_config = "config/agents.yaml"
    tasks_config = "config/tasks.yaml"

    @agent
    def affordability_agent(self) -> Agent:
        return Agent(
            config=self.agents_config["affordability_agent"],
            llm=get_cloud_llm_groq(),
            # llm=get_local_llm(),
            verbose=True,
        )

    @agent
    def valuation_agent(self) -> Agent:
        if os.getenv("VALUATION_LLM_PROVIDER", "groq").strip().lower() == "openrouter":
            return IsolatedValuationAgent(
                config=self.agents_config["valuation_agent"],
                llm=OpenRouterValuationLLM(model=configured_model(), temperature=0.1),
                allow_delegation=False,
                max_iter=1,
                verbose=False,
            )
        return Agent(
            config=self.agents_config["valuation_agent"],
            #llm=get_cloud_llm_gemini(),
            # llm=get_local_llm(),
            llm=get_cloud_llm_groq(),
            verbose=True,
        )

    @agent
    def market_researcher(self) -> Agent:
        return Agent(
            config=self.agents_config["market_researcher"],
            # llm=get_local_llm(),
            llm=get_cloud_llm_groq(),
            verbose=True,
        )

    @agent
    def underwriting_strategist(self) -> Agent:
        return Agent(
            config={
                "role": "Chief Underwriting Strategist",
                "goal": (
                    "Synthesize affordability, valuation, and market research "
                    "to make a final lending decision and produce an audit-ready memo."
                ),
                "backstory": (
                    "You are a veteran credit committee chair with 20 years "
                    "of experience in mortgage lending."
                ),
            },
            llm=get_local_llm(),
            verbose=True,
        )

    @task
    def affordability_task(self) -> Task:
        return Task(
            config=self.tasks_config["affordability_task"],
            agent=self.affordability_agent(),
            output_pydantic=AffordabilityOutput
        )

    @task
    def valuation_task(self) -> Task:
        agent = self.valuation_agent()
        config = dict(self.tasks_config["valuation_task"])
        if isinstance(agent, IsolatedValuationAgent):
            config["description"] = VALUATION_PROMPT
        return Task(
            config=config,
            agent=agent,
            output_pydantic=ValuationOutput,
            expected_output=(
                "A valuation report containing predicted_value, "
                "overvaluation_pct, ltv, collateral_risk and notes."
            ),
        )

    @task
    def market_research_task(self) -> Task:
        return Task(
            config=self.tasks_config["market_research_task"],
            agent=self.market_researcher(),
            output_pydantic=MarketResearchOutput
        )

    @task
    def underwriting_decision_task(self) -> Task:
        return Task(
            config=self.tasks_config["underwriting_decision_task"],
            agent=self.underwriting_strategist(),
            context=[
                self.affordability_task(),
                self.valuation_task(),
                self.market_research_task(),
            ],
            output_pydantic=UnderwritingDecision,       
        )

    @crew
    def crew(self) -> Crew:
        return Crew(
            agents=[
                self.affordability_agent(),
                self.valuation_agent(),
                self.market_researcher(),
                self.underwriting_strategist(),
            ],
            tasks=[
                self.affordability_task(),
                self.valuation_task(),
                self.market_research_task(),
                self.underwriting_decision_task(),
            ],
            process=Process.sequential,
            verbose=True,
        )


class InvalidValuation(ValueError):
    pass


def run_underwriting(crew: Crew, inputs: dict):
    """Run the synchronous RF lookup and crew together in the worker thread."""
    predicted = ValuationLookupTool.predict(**inputs["property_specs"])
    if not math.isfinite(predicted) or round(predicted, 2) <= 0:
        raise ValueError("Invalid RF valuation")
    figures = {
        "predicted_value": round(predicted, 2),
        "overvaluation_pct": round((inputs["asking_price"] - predicted) / predicted * 100, 2),
        "ltv": round(inputs["loan_amount"] / predicted * 100, 2),
    }

    def verify_valuation(valuation_task):
        valuation = valuation_task.pydantic
        if not isinstance(valuation, ValuationOutput):
            raw = valuation_task.raw
            if isinstance(raw, str):
                raw = raw.strip()
                fence = re.fullmatch(r"(?P<fence>`{3,})(?:json)?[ \t]*\r?\n(?P<body>.*?)\r?\n(?P=fence)", raw, re.DOTALL | re.IGNORECASE)
                if fence:
                    raw = fence["body"]
            try:
                valuation = ValuationOutput.model_validate_json(raw)
            except ValueError as e:
                raise InvalidValuation(f"Invalid valuation agent output: {e}") from e
        valuation_task.pydantic = valuation.model_copy(update=figures)
        valuation_task.raw = valuation_task.pydantic.model_dump_json()

    # CrewAI builds downstream context from raw task output.
    crew.tasks[1].callback = verify_valuation
    result = crew.kickoff(inputs={**inputs, **figures})
    if result.pydantic is None:
        return result
    if len(result.tasks_output) < 3:
        raise InvalidValuation("Invalid valuation agent output: missing task outputs")
    verify_valuation(result.tasks_output[1])
    if isinstance(result.pydantic, UnderwritingDecision):
        result.pydantic.ltv = figures["ltv"]
    return result
