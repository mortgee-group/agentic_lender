import os

import httpx


AI_SERVICE_URL = os.getenv(
    "AI_SERVICE_URL",
    "http://localhost:5000",
)


# Canonical AL-Core property categories mapped to the actual
# categories learned by the fitted Random Forest model.
RF_PROPERTY_TYPE_MAP = {
    "APARTMENT": "Apartment",
    "DETACHED": "Detached",
    "SEMI_DETACHED": "Semi-D",
    "TERRACED": "Terrace",
    "END_OF_TERRACE": "End of Terrace",
    "BUNGALOW": "Bungalow",
    "DUPLEX": "Duplex",
    "SITE": "Site",
    "TOWN_HOUSE": "Townhouse",
    "HOUSE": "House",
    "STUDIO": "Studio",
}


async def predict_property_value(property_data: dict) -> dict:
    """
    Request a standalone property price estimate from AL-AI.

    Translate canonical property categories to the actual
    categories used during RF model training.
    """

    # Copy the request to preserve the original property details.
    payload = property_data.copy()

    payload["property_type"] = RF_PROPERTY_TYPE_MAP[
        property_data["property_type"]
    ]

    async with httpx.AsyncClient(
        timeout=30.0,
        follow_redirects=False,
    ) as client:

        response = await client.post(
            f"{AI_SERVICE_URL.rstrip('/')}/api/v1/ml/predict/rf",
            json=payload,
        )

        response.raise_for_status()

        return response.json()


async def assess_application(application_data: dict) -> dict:
    """Request property valuation and affordability assessment from AL-AI."""

    async with httpx.AsyncClient(timeout=30.0) as client:
        response = await client.post(
            f"{AI_SERVICE_URL}/api/v1/ai/assess",
            json=application_data,
        )

        response.raise_for_status()

        return response.json()


async def underwrite_application(application_data: dict) -> dict:
    """Request a full underwriting decision from AL-AI."""

    async with httpx.AsyncClient(timeout=200.0) as client:
        response = await client.post(
            f"{AI_SERVICE_URL}/api/v1/ai/underwrite",
            json=application_data,
        )

        response.raise_for_status()

        return response.json()

async def stress_test_portfolio(payload: dict) -> dict:
    """Forward database-owned scenario inputs to the read-only stress engine."""
    async with httpx.AsyncClient(timeout=60.0, follow_redirects=False) as client:
        response = await client.post(
            f"{AI_SERVICE_URL.rstrip('/')}/api/v1/ai/stress-test",
            json=payload,
        )
        response.raise_for_status()
        return response.json()
