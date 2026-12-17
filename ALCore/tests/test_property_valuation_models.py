import pytest
from pydantic import ValidationError

from app.models import (
    PropertyDetails,
    PropertyValuationRequest,
    PropertyValuationResponse,
)


def valid_property():
    """Synthetic property details."""

    return {
        "county": "Kilkenny",
        "floor_area": 120,
        "bedrooms": 3,
        "bathrooms": 2,
        "year_built": 2005,
        "property_type": "SEMI_DETACHED",
        "ber_rating": "B2",
    }


def test_valid_property_valuation_request():
    request = PropertyValuationRequest(**valid_property())

    assert request.model_dump() == valid_property()


@pytest.mark.parametrize(
    "property_type",
    [
        "APARTMENT",
        "DETACHED",
        "SEMI_DETACHED",
        "TERRACED",
        "BUNGALOW",
        "TOWN_HOUSE",
        "COMMERCIAL",
        "OTHER",
        "END_OF_TERRACE",
        "DUPLEX",
        "SITE",
        "UNKNOWN",
    ],
)
def test_application_property_categories(property_type):
    data = valid_property()
    data["property_type"] = property_type

    property_details = PropertyDetails(**data)

    assert property_details.property_type == property_type


@pytest.mark.parametrize(
    "property_type",
    [
        "COMMERCIAL",
        "OTHER",
        "UNKNOWN",
    ],
)
def test_valuation_rejects_application_only_categories(
    property_type,
):
    data = valid_property()
    data["property_type"] = property_type

    with pytest.raises(ValidationError):
        PropertyValuationRequest(**data)


@pytest.mark.parametrize(
    "value,expected",
    [
        ("Semi-Detached", "SEMI_DETACHED"),
        (" semi_detached ", "SEMI_DETACHED"),
        ("Flat", "APARTMENT"),
        ("FLAT", "APARTMENT"),
        ("End of Terrace", "END_OF_TERRACE"),
        ("END_OF_TERRACED", "END_OF_TERRACE"),
    ],
)
def test_property_type_normalisation(value, expected):
    data = valid_property()
    data["property_type"] = value

    request = PropertyValuationRequest(**data)

    assert request.property_type == expected


def test_county_and_ber_normalisation():
    data = valid_property()

    data.update({
        "county": " kilkenny ",
        "ber_rating": " b2 ",
    })

    request = PropertyValuationRequest(**data)

    assert request.county == "Kilkenny"
    assert request.ber_rating == "B2"


@pytest.mark.parametrize(
    "field",
    [
        "county",
        "floor_area",
        "bedrooms",
        "bathrooms",
        "year_built",
        "property_type",
        "ber_rating",
    ],
)
def test_valuation_requires_all_fields(field):
    data = valid_property()
    del data[field]

    with pytest.raises(ValidationError):
        PropertyValuationRequest(**data)


@pytest.mark.parametrize(
    "field,value",
    [
        ("county", ""),
        ("county", "   "),
        ("floor_area", 0),
        ("floor_area", -1),
        ("floor_area", float("inf")),
        ("floor_area", float("nan")),
        ("floor_area", True),
        ("bedrooms", -1),
        ("bedrooms", 2.5),
        ("bedrooms", True),
        ("bathrooms", -1),
        ("bathrooms", 1.5),
        ("bathrooms", True),
        ("year_built", 1799),
        ("year_built", 2031),
        ("year_built", 2005.5),
        ("year_built", True),
        ("property_type", "INVALID"),
        ("ber_rating", "INVALID"),
    ],
)
def test_valuation_rejects_invalid_values(field, value):
    data = valid_property()
    data[field] = value

    with pytest.raises(ValidationError):
        PropertyValuationRequest(**data)


@pytest.mark.parametrize(
    "field,value",
    [
        ("applicationId", "application-123"),
        ("borrowerId", "borrower-123"),
        ("brokerId", "broker-123"),
        ("householdAnnualGrossIncome", 75000),
        ("existingDebtLiabilities", 10000),
        ("deposit", 50000),
        ("sellerAskingPrice", 350000),
        ("requestedMortgageTerm", 30),
        ("requestedLoanAmount", 300000),
    ],
)
def test_valuation_rejects_extra_fields(field, value):
    data = valid_property()
    data[field] = value

    with pytest.raises(ValidationError):
        PropertyValuationRequest(**data)


def test_valid_valuation_response():
    response = PropertyValuationResponse(
        model="rf",
        prediction=509479.25,
    )

    assert response.model_dump() == {
        "model": "rf",
        "prediction": 509479.25,
    }


@pytest.mark.parametrize(
    "data",
    [
        {"model": "knn", "prediction": 350000},
        {"model": "rf", "prediction": 0},
        {"model": "rf", "prediction": -350000},
        {"model": "rf", "prediction": float("inf")},
        {"model": "rf", "prediction": float("nan")},
        {"model": "rf", "prediction": "350000"},
        {"model": "rf", "prediction": True},
        {"model": "rf"},
        {"prediction": 350000},
        {},
    ],
)
def test_valuation_rejects_invalid_response(data):
    with pytest.raises(ValidationError):
        PropertyValuationResponse(**data)


@pytest.mark.parametrize(
    "property_type",
    [
        "APARTMENT",
        "DETACHED",
        "SEMI_DETACHED",
        "TERRACED",
        "END_OF_TERRACE",
        "BUNGALOW",
        "DUPLEX",
        "SITE",
        "TOWN_HOUSE",
        "HOUSE",
        "STUDIO",
    ],
)
def test_valuation_accepts_trained_property_categories(
    property_type,
):
    data = valid_property()
    data["property_type"] = property_type

    request = PropertyValuationRequest(**data)

    assert request.property_type == property_type


@pytest.mark.parametrize(
    "value,expected",
    [
        ("Semi-D", "SEMI_DETACHED"),
        ("Terrace", "TERRACED"),
        ("Townhouse", "TOWN_HOUSE"),
    ],
)
def test_valuation_accepts_rf_category_aliases(
    value,
    expected,
):
    data = valid_property()
    data["property_type"] = value

    request = PropertyValuationRequest(**data)

    assert request.property_type == expected


@pytest.mark.parametrize(
    "county",
    [
        "Carlow",
        "Cavan",
        "Clare",
        "Cork",
        "Donegal",
        "Dublin",
        "Galway",
        "Kerry",
        "Kildare",
        "Kilkenny",
        "Laois",
        "Leitrim",
        "Limerick",
        "Longford",
        "Louth",
        "Mayo",
        "Meath",
        "Monaghan",
        "Offaly",
        "Roscommon",
        "Sligo",
        "Tipperary",
        "Waterford",
        "Westmeath",
        "Wexford",
        "Wicklow",
    ],
)
def test_valuation_accepts_supported_counties(county):
    data = valid_property()
    data["county"] = county

    request = PropertyValuationRequest(**data)

    assert request.county == county


@pytest.mark.parametrize(
    "county",
    [
        "London",
        "Invalid County",
        "Unknown",
        "Antrim",
        "Tyrone",
        "Down",
        "Armagh",
        "Derry",
        "Fermanagh",
    ],
)
def test_valuation_rejects_unsupported_counties(county):
    data = valid_property()
    data["county"] = county

    with pytest.raises(ValidationError):
        PropertyValuationRequest(**data)


@pytest.mark.parametrize(
    "ber_rating",
    [
        "A1", "A2", "A3",
        "B1", "B2", "B3",
        "C1", "C2", "C3",
        "D1", "D2",
        "E1", "E2",
        "F", "G",
    ],
)
def test_valuation_accepts_supported_ber_grades(
    ber_rating,
):
    data = valid_property()
    data["ber_rating"] = ber_rating

    request = PropertyValuationRequest(**data)

    assert request.ber_rating == ber_rating


@pytest.mark.parametrize(
    "ber_rating",
    ["EXEMPT", "UNKNOWN"],
)
def test_valuation_rejects_unsupported_ber_grades(
    ber_rating,
):
    data = valid_property()
    data["ber_rating"] = ber_rating

    with pytest.raises(ValidationError):
        PropertyValuationRequest(**data)


def test_application_still_accepts_exempt_ber():
    """Standalone restrictions must not break applications."""

    data = valid_property()
    data["ber_rating"] = "EXEMPT"

    property_details = PropertyDetails(**data)

    assert property_details.ber_rating == "EXEMPT"