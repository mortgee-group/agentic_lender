from unittest.mock import AsyncMock, Mock

import httpx
import pytest

import app.ai_client as ai_client


def valid_property():
    """Synthetic property details for RF prediction tests."""

    return {
        "county": "Kilkenny",
        "floor_area": 120,
        "bedrooms": 3,
        "bathrooms": 2,
        "year_built": 2005,
        "property_type": "SEMI_DETACHED",
        "ber_rating": "B2",
    }


def expected_rf_payload():
    """Expected property data after RF category translation."""

    data = valid_property()
    data["property_type"] = "Semi-D"

    return data


@pytest.fixture
def anyio_backend():
    return "asyncio"


@pytest.fixture
def local_config(monkeypatch):
    """Configure the AI client for local development."""

    monkeypatch.setattr(
        ai_client,
        "AI_SERVICE_URL",
        "http://localhost:5000",
    )


@pytest.fixture
def mock_http_client(monkeypatch):
    """Mock the asynchronous HTTP client."""

    client = AsyncMock()

    context_manager = AsyncMock()
    context_manager.__aenter__.return_value = client
    context_manager.__aexit__.return_value = False

    client_factory = Mock(return_value=context_manager)

    monkeypatch.setattr(
        ai_client.httpx,
        "AsyncClient",
        client_factory,
    )

    return client, client_factory


def prediction_response():
    """Synthetic successful RF response."""

    return httpx.Response(
        status_code=200,
        json={
            "model": "rf",
            "prediction": 509479.25,
        },
        request=httpx.Request(
            "POST",
            "http://localhost:5000/api/v1/ml/predict/rf",
        ),
    )


@pytest.mark.anyio
async def test_predict_property_value_local_success(
    local_config,
    mock_http_client,
):
    client, client_factory = mock_http_client

    client.post.return_value = prediction_response()

    result = await ai_client.predict_property_value(
        valid_property()
    )

    assert result == {
        "model": "rf",
        "prediction": 509479.25,
    }

    client_factory.assert_called_once_with(
        timeout=30.0,
        follow_redirects=False,
    )

    client.post.assert_awaited_once_with(
        "http://localhost:5000/api/v1/ml/predict/rf",
        json=expected_rf_payload(),
    )


@pytest.mark.anyio
async def test_prediction_handles_trailing_slash(
    local_config,
    mock_http_client,
    monkeypatch,
):
    monkeypatch.setattr(
        ai_client,
        "AI_SERVICE_URL",
        "http://localhost:5000/",
    )

    client, _ = mock_http_client

    client.post.return_value = prediction_response()

    await ai_client.predict_property_value(
        valid_property()
    )

    client.post.assert_awaited_once_with(
        "http://localhost:5000/api/v1/ml/predict/rf",
        json=expected_rf_payload(),
    )


@pytest.mark.anyio
async def test_prediction_connection_failure(
    local_config,
    mock_http_client,
):
    client, _ = mock_http_client

    client.post.side_effect = httpx.ConnectError(
        "Synthetic connection failure"
    )

    with pytest.raises(httpx.RequestError):
        await ai_client.predict_property_value(
            valid_property()
        )


@pytest.mark.anyio
async def test_prediction_timeout(
    local_config,
    mock_http_client,
):
    client, _ = mock_http_client

    client.post.side_effect = httpx.ReadTimeout(
        "Synthetic timeout"
    )

    with pytest.raises(httpx.RequestError):
        await ai_client.predict_property_value(
            valid_property()
        )


@pytest.mark.anyio
@pytest.mark.parametrize(
    "status_code",
    [302, 401, 403, 422, 429, 500, 503],
)
async def test_prediction_upstream_http_failure(
    status_code,
    local_config,
    mock_http_client,
):
    client, _ = mock_http_client

    client.post.return_value = httpx.Response(
        status_code=status_code,
        request=httpx.Request(
            "POST",
            "http://localhost:5000/api/v1/ml/predict/rf",
        ),
    )

    with pytest.raises(httpx.HTTPStatusError):
        await ai_client.predict_property_value(
            valid_property()
        )


@pytest.mark.anyio
async def test_prediction_invalid_json_response(
    local_config,
    mock_http_client,
):
    client, _ = mock_http_client

    client.post.return_value = httpx.Response(
        status_code=200,
        content=b"Invalid JSON",
        request=httpx.Request(
            "POST",
            "http://localhost:5000/api/v1/ml/predict/rf",
        ),
    )

    with pytest.raises(ValueError):
        await ai_client.predict_property_value(
            valid_property()
        )


@pytest.mark.anyio
@pytest.mark.parametrize(
    "canonical_value,rf_value",
    [
        ("APARTMENT", "Apartment"),
        ("DETACHED", "Detached"),
        ("SEMI_DETACHED", "Semi-D"),
        ("TERRACED", "Terrace"),
        ("END_OF_TERRACE", "End of Terrace"),
        ("BUNGALOW", "Bungalow"),
        ("DUPLEX", "Duplex"),
        ("SITE", "Site"),
        ("TOWN_HOUSE", "Townhouse"),
        ("HOUSE", "House"),
        ("STUDIO", "Studio"),
    ],
)
async def test_prediction_translates_property_categories(
    canonical_value,
    rf_value,
    local_config,
    mock_http_client,
):
    client, _ = mock_http_client

    client.post.return_value = prediction_response()

    data = valid_property()
    data["property_type"] = canonical_value

    expected_payload = data.copy()
    expected_payload["property_type"] = rf_value

    result = await ai_client.predict_property_value(data)

    assert result["model"] == "rf"

    client.post.assert_awaited_once_with(
        "http://localhost:5000/api/v1/ml/predict/rf",
        json=expected_payload,
    )


@pytest.mark.anyio
async def test_prediction_does_not_modify_original_property_data(
    local_config,
    mock_http_client,
):
    client, _ = mock_http_client

    client.post.return_value = prediction_response()

    data = valid_property()
    original_data = data.copy()

    await ai_client.predict_property_value(data)

    assert data == original_data

    assert data["property_type"] == "SEMI_DETACHED"

    sent_payload = client.post.await_args.kwargs["json"]

    assert sent_payload["property_type"] == "Semi-D"

    assert sent_payload is not data