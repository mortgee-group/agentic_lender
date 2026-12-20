"""OpenAPI presentation metadata. Does not change runtime API contracts."""

API_DESCRIPTION = """
Backend for the Agentic Lender prototype.

**Authentication:** obtain a Firebase ID token in AL-Mobile or AL-Web, then
use **Authorize** with the token (without the `Bearer` prefix).
The server verifies the identity, registered role and application access.

**Mortgage workflow:** submit → pay the sandbox appraisal fee → assess →
AI underwrite → human decision. Approved loans proceed to tokenization, simulated
funding and simulated closure; rejected loans close without funding.

Use synthetic data and Stripe test credentials only. Funding and settlement
do not transfer money. A successful health check does not verify dependencies.
"""

OPENAPI_TAGS = [
    {"name": "System", "description": "API availability."},
    {"name": "Identity & Access", "description": "Firebase identity, profile registration and role access checks."},
    {"name": "Property Valuations", "description": "Standalone borrower RF price estimates; no application, fee or saved evidence required."},
    {"name": "Mortgage Applications", "description": "Submit mortgages and read authorised applications and lifecycle state."},
    {"name": "Appraisal Payments", "description": "Stripe sandbox checkout and verified payment status. Payment is required before assessment."},
    {"name": "Assessment & Collateral", "description": "Run the property and affordability assessment or retrieve its saved evidence."},
    {"name": "Underwriting & Decisions", "description": "AI committee deliberation, saved reasoning and human lending decisions."},
    {"name": "Blockchain & Audit", "description": "Mint approved loan notes, read tokenization records and verify committed lending evidence."},
    {"name": "Application Lifecycle", "description": "Record simulated funding and settlement after approval and tokenization."},
    {"name": "Portfolio Stress Testing", "description": "Read-only interest rate and property value scenarios for the underwriter."},
    {"name": "Messaging", "description": "Application contacts, private conversations and message history."},
    {"name": "Borrower Feedback", "description": "Submit and retrieve the authenticated borrower's own support requests and reviews."},
]

SWAGGER_UI_PARAMETERS = {
    "docExpansion": "none",
    "filter": True,
    "displayRequestDuration": True,
    "defaultModelsExpandDepth": 0,
    "persistAuthorization": False,
}


def documented_errors(*codes, descriptions=None):
    """Describe standard HTTPException responses without changing handlers."""
    defaults = {
        400: "Invalid request.",
        401: "Missing, invalid or expired Firebase ID token.",
        403: "Required profile, role or resource permission is missing.",
        404: "Requested resource was not found.",
        409: "Current application or resource state does not permit the operation.",
        502: "An upstream service returned an error or invalid response.",
        503: "A required service is unavailable.",
    }
    descriptions = descriptions or {}
    return {
        code: {
            "description": descriptions.get(code, defaults[code]),
            "content": {
                "application/json": {
                    "schema": {
                        "type": "object",
                        "properties": {"detail": {"type": "string"}},
                        "required": ["detail"],
                    }
                }
            },
        }
        for code in codes
    }


def request_examples(examples):
    """Supply synthetic examples without modifying request models."""
    return {
        "requestBody": {
            "content": {
                "application/json": {"examples": examples}
            }
        }
    }


def response_example(description, value):
    """Add an illustrative response for endpoints without typed output."""
    return {"description": description, "content": {"application/json": {"example": value}}}
