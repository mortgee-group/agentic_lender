"""Safe read-only projection of saved collateral assessment evidence."""

from math import isfinite


METRIC_KEYS = (
    "overvaluation_pct",
    "ltv",
    "dti",
    "stress_tested_repayment",
    "max_borrowing_capacity",
    "ecb_benchmark_rate",
    "stress_test_rate",
)


def finite_number(value):
    """Firestore legacy records may have missing or malformed metrics."""
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        return None
    return value if isfinite(value) else None


def assessment_metrics(assessment):
    """Persist only known numeric AL-AI outputs, never arbitrary payload data."""
    return {
        key: value
        for key in METRIC_KEYS
        if (value := finite_number(assessment.get(key))) is not None
    }


def collateral_projection(application_id, valuation_id, valuation):
    """Do not infer assessment values for older records."""
    metrics = valuation.get("assessmentMetrics")
    if not isinstance(metrics, dict):
        metrics = {}
    predicted = finite_number(valuation.get("valuationPrediction"))
    return {
        "applicationId": application_id,
        "valuationId": valuation_id,
        "assessedAt": valuation.get("createdAt"),
        "predicted_value": predicted if predicted is not None and predicted > 0 else None,
        **{key: finite_number(metrics.get(key)) for key in METRIC_KEYS},
    }
