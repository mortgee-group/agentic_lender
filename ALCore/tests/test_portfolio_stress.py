"""Offline portfolio eligibility, response integrity and scenario contract tests."""
from datetime import datetime, timezone
from unittest import IsolatedAsyncioTestCase
from unittest.mock import AsyncMock
from pydantic import ValidationError

from app.models import LoanApplicationResponse
from app.portfolio_stress import PortfolioStressRequest, prepare_portfolio, run_portfolio_scenario


def application(identifier, status="APPLIED", income=85000, property_type="SEMI_DETACHED"):
    now = datetime.now(timezone.utc)
    return LoanApplicationResponse(
        applicationId=identifier, borrowerId="borrower", brokerId="broker",
        lifecycleStatus=status, householdAnnualGrossIncome=income,
        existingDebtLiabilities=4800, deposit=70000, requestedMortgageTerm=30,
        sellerAskingPrice=350000, createdAt=now, updatedAt=now,
        property={"county":"Kildare", "floor_area":120, "bedrooms":3,
                  "bathrooms":2, "year_built":2010, "property_type":property_type, "ber_rating":"B2"},
    )


SCENARIO = PortfolioStressRequest(current_rate_pct=3.75, rate_shock_bps=200, property_drop_pct=10)


async def fake_stress(payload):
    rows = [{
        "applicationId": record["applicationId"], "stressed_repayment": 1800,
        "stressed_dti": 35, "stressed_ltv": 95, "original_risk_rating": 2,
        "stressed_risk_rating": 3, "verdict": "MARGINAL",
    } for record in payload["applications"]]
    return {"rate_shock_bps": payload["rate_shock_bps"], "property_drop_pct": payload["property_drop_pct"],
            "summary": {"total": len(rows), "become_unaffordable": 0,
                        "ltv_breaches_90": len(rows), "ltv_breaches_100": 0}, "results": rows}


class TestPortfolioStress(IsolatedAsyncioTestCase):
    def test_scenario_rejects_out_of_range_and_client_records(self):
        for inputs in [{"rate_shock_bps":501}, {"property_drop_pct":-1},
                       {"current_rate_pct":float("nan")}, {"applications":[]}, {"rate_shock_bps":True}]:
            with self.assertRaises(ValidationError):
                PortfolioStressRequest.model_validate({**SCENARIO.model_dump(), **inputs})

    def test_eligibility_and_model_category(self):
        rows, skipped, metadata, active = prepare_portfolio([
            application("active"), application("closed", "CLOSED"), application("funded", "FUNDED"),
            application("zero", income=0), application("unsupported", property_type="COMMERCIAL"),
        ], SCENARIO)
        self.assertEqual(active, 3)
        self.assertEqual([x["applicationId"] for x in rows], ["active"])
        self.assertEqual(rows[0]["property"]["property_type"], "Semi-D")
        self.assertNotIn("borrowerId", rows[0])
        self.assertEqual(metadata["active"]["principal"], 280000)
        self.assertEqual({x["applicationId"] for x in skipped}, {"zero", "unsupported"})

    async def test_empty_portfolio_no_upstream_request(self):
        call = AsyncMock()
        response = await run_portfolio_scenario([application("closed", "CLOSED")], SCENARIO, call)
        call.assert_not_awaited()
        self.assertEqual(response["summary"]["total"], 0)

    async def test_batched_response_is_complete(self):
        records = [application(str(i)) for i in range(51)]
        call = AsyncMock(side_effect=fake_stress)
        response = await run_portfolio_scenario(records, SCENARIO, call)
        self.assertEqual(call.await_count, 2)
        self.assertEqual(response["summary"]["total"], 51)
        self.assertEqual(response["summary"]["ltv_breaches_90"], 51)
        self.assertEqual(response["results"][0]["principal"], 280000)

    async def test_rejects_wrong_application_result(self):
        async def wrong(payload):
            response = await fake_stress(payload)
            response["results"][0]["applicationId"] = "different"
            return response
        with self.assertRaises(ValueError):
            await run_portfolio_scenario([application("A")], SCENARIO, wrong)

    async def test_rejects_mismatched_shock_and_counts(self):
        for key in ["scenario", "total"]:
            async def wrong(payload):
                response = await fake_stress(payload)
                if key == "scenario":
                    response["rate_shock_bps"] = 0
                else:
                    response["summary"]["total"] = 2
                return response
            with self.assertRaises(ValueError):
                await run_portfolio_scenario([application("A")], SCENARIO, wrong)


# These endpoint tests require the configured AL-Core Firebase test environment.
def test_gateway_requires_underwriter(monkeypatch):
    from app import main, permissions
    from app.auth import verify_firebase_token
    from app.models import UserProfile, UserRole
    from fastapi.testclient import TestClient
    from unittest.mock import Mock

    read = Mock(return_value=[])
    monkeypatch.setattr(main, "list_applications_for_user", read)
    main.app.dependency_overrides[verify_firebase_token] = lambda: {"uid":"test"}
    try:
        for role, status in [(UserRole.BORROWER,403),(UserRole.BROKER,403),(UserRole.UNDERWRITER,200)]:
            monkeypatch.setattr(permissions, "get_user_profile",
                lambda _:UserProfile(uid="test",email="test@example.com",role=role))
            response=TestClient(main.app).post("/portfolio/stress-test",json=SCENARIO.model_dump())
            assert response.status_code==status
            if status==403:
                read.assert_not_called()
        read.assert_called_once_with(uid="test",role="underwriter")
    finally:
        main.app.dependency_overrides.clear()
