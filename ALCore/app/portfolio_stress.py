"""Read-only portfolio scenario gateway to AL-AI's ML-backed stress engine."""
from math import isfinite
from typing import Literal
from pydantic import BaseModel, ConfigDict, Field, ValidationError
from app.models import ApplicationStatus, LoanApplicationResponse, PropertyValuationRequest
from app.ai_client import RF_PROPERTY_TYPE_MAP

ACTIVE = {
    ApplicationStatus.APPLIED,
    ApplicationStatus.AI_DELIBERATED,
    ApplicationStatus.UNDERWRITER_APPROVED,
}
BATCH_SIZE = 50


class PortfolioStressRequest(BaseModel):
    model_config = ConfigDict(extra="forbid", allow_inf_nan=False)
    current_rate_pct: float = Field(ge=0, le=30, strict=True)
    rate_shock_bps: int = Field(ge=0, le=500, strict=True)
    property_drop_pct: float = Field(ge=0, le=50, strict=True)


class ScenarioResult(BaseModel):
    model_config = ConfigDict(allow_inf_nan=False)
    applicationId: str
    stressed_repayment: float = Field(ge=0)
    stressed_dti: float = Field(ge=0)
    stressed_ltv: float = Field(ge=0)
    stressed_risk_rating: int = Field(ge=1, le=5)
    original_risk_rating: int = Field(ge=1, le=5)
    verdict: Literal["AFFORDABLE", "MARGINAL", "UNAFFORDABLE"]


class ScenarioSummary(BaseModel):
    total: int = Field(ge=0)
    become_unaffordable: int = Field(ge=0)
    ltv_breaches_90: int = Field(ge=0)
    ltv_breaches_100: int = Field(ge=0)


class ScenarioResponse(BaseModel):
    model_config = ConfigDict(allow_inf_nan=False)
    rate_shock_bps: int
    property_drop_pct: float
    summary: ScenarioSummary
    results: list[ScenarioResult]


def prepare_portfolio(applications: list[LoanApplicationResponse], scenario: PortfolioStressRequest):
    """Use only database-owned active records and trained ML categories."""
    eligible = []
    skipped = []
    metadata = {}
    active_count = 0

    for app in applications:
        if app.lifecycleStatus not in ACTIVE:
            continue
        active_count += 1
        try:
            property_data = PropertyValuationRequest.model_validate(
                app.property.model_dump()
            ).model_dump()
        except ValidationError:
            skipped.append({"applicationId": app.applicationId, "reason": "Property categories outside the trained RF model"})
            continue
        # The AL-AI engine derives principal from asking price minus deposit.
        principal = app.sellerAskingPrice - app.deposit
        values = (app.householdAnnualGrossIncome, app.existingDebtLiabilities,
                  app.sellerAskingPrice, app.deposit, principal)
        if (not all(isfinite(value) for value in values)
                or app.householdAnnualGrossIncome <= 0 or app.existingDebtLiabilities < 0
                or app.deposit < 0 or principal <= 0):
            skipped.append({"applicationId": app.applicationId, "reason": "Invalid financial inputs or zero income"})
            continue
        # Send the actual RF category label rather than a legacy alias.
        property_data["property_type"] = RF_PROPERTY_TYPE_MAP[property_data["property_type"]]
        eligible.append({
            "applicationId": app.applicationId,
            "householdAnnualGrossIncome": app.householdAnnualGrossIncome,
            "existingDebtLiabilities": app.existingDebtLiabilities,
            "sellerAskingPrice": app.sellerAskingPrice,
            "deposit": app.deposit,
            "requestedMortgageTerm": app.requestedMortgageTerm,
            "current_rate_pct": scenario.current_rate_pct,
            "property": property_data,
        })
        metadata[app.applicationId] = {"county": app.property.county, "principal": principal}

    return eligible, skipped, metadata, active_count


async def run_portfolio_scenario(applications, scenario, request_stress):
    eligible, skipped, metadata, active_count = prepare_portfolio(applications, scenario)
    rows = []
    totals = {"total": 0, "become_unaffordable": 0, "ltv_breaches_90": 0, "ltv_breaches_100": 0}
    for start in range(0, len(eligible), BATCH_SIZE):
        batch = eligible[start:start+BATCH_SIZE]
        response = ScenarioResponse.model_validate(await request_stress({
            "rate_shock_bps": scenario.rate_shock_bps,
            "property_drop_pct": scenario.property_drop_pct,
            "applications": batch,
        }))
        expected = {item["applicationId"] for item in batch}
        actual = {item.applicationId for item in response.results}
        summary = response.summary
        if (response.rate_shock_bps != scenario.rate_shock_bps
                or response.property_drop_pct != scenario.property_drop_pct
                or actual != expected or len(response.results) != len(batch)
                or summary.total != len(batch)
                or summary.become_unaffordable != sum(item.verdict == "UNAFFORDABLE" for item in response.results)
                or not 0 <= summary.ltv_breaches_100 <= summary.ltv_breaches_90 <= len(batch)):
            raise ValueError("Invalid or mismatched stress test result")
        for key in totals:
            totals[key] += getattr(summary, key)
        for row in response.results:
            rows.append({**row.model_dump(), **metadata[row.applicationId]})

    return {
        **scenario.model_dump(),
        "accessibleCount": len(applications),
        "activeCount": active_count,
        "excludedClosedCount": len(applications) - active_count,
        "skipped": skipped,
        "summary": totals,
        "results": rows,
    }
