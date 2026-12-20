"""Regression checks for the public Swagger/OpenAPI documentation."""

from app.main import app
from app.models import (
    ConversationCreate,
    LoanApplicationCreate,
    MessageCreate,
    PropertyValuationRequest,
    ReviewCreate,
    SupportRequestCreate,
    UnderwriterDecisionRequest,
    UserProfileCreate,
)
from app.portfolio_stress import PortfolioStressRequest


def test_all_operations_have_one_documented_group():
    schema = app.openapi()
    tags = {tag["name"] for tag in schema["tags"]}
    used_tags = set()

    for path, methods in schema["paths"].items():
        for method, operation in methods.items():
            if method not in {"get", "post", "patch", "put", "delete", "head", "options"}:
                continue
            assert len(operation["tags"]) == 1, (method, path)
            assert operation["tags"][0] in tags, (method, path)
            used_tags.update(operation["tags"])
            assert operation.get("summary"), (method, path)
            assert operation.get("description"), (method, path)
            if path != "/health":
                assert operation.get("security"), (method, path)
                assert "401" in operation["responses"], (method, path)

    assert used_tags == tags
    assert "default" not in tags


def test_documentation_explains_assessment_payment_gate():
    paths = app.openapi()["paths"]
    assessment = paths["/applications/{application_id}/assess"]["post"]
    assert assessment["tags"] == ["Assessment & Collateral"]
    assert "PAID" in assessment["description"]
    assert "409" in assessment["responses"]
    assert "requestBody" not in assessment

    payment = paths["/applications/{application_id}/appraisal-payment/verify"]["post"]
    assert payment["tags"] == ["Appraisal Payments"]
    assert "requestBody" not in payment
    assert "502" in payment["responses"]
    assert "503" in payment["responses"]


def test_request_examples_are_valid_and_keep_request_schemas():
    paths = app.openapi()["paths"]
    models = {
        "/users/me": ("post", UserProfileCreate),
        "/property-valuations": ("post", PropertyValuationRequest),
        "/applications": ("post", LoanApplicationCreate),
        "/portfolio/stress-test": ("post", PortfolioStressRequest),
        "/applications/{application_id}/decision": ("patch", UnderwriterDecisionRequest),
        "/applications/{application_id}/conversations": ("post", ConversationCreate),
        "/conversations/{conversation_id}/messages": ("post", MessageCreate),
        "/support-requests": ("post", SupportRequestCreate),
        "/reviews": ("post", ReviewCreate),
    }

    for path, (method, model) in models.items():
        content = paths[path][method]["requestBody"]["content"]["application/json"]
        assert content["schema"]
        assert content["examples"]
        for example in content["examples"].values():
            model.model_validate(example["value"])


def test_swagger_starts_collapsed_and_does_not_save_authorization():
    assert app.swagger_ui_parameters["docExpansion"] == "none"
    assert app.swagger_ui_parameters["filter"] is True
    assert app.swagger_ui_parameters["persistAuthorization"] is False
