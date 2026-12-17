# Borrower Property Valuation API

Supports AL-Mobile's fair-price feature (SCRUM-7, SCRUM-10, SCRUM-12; GitHub issue #50) using AL-AI's existing Random Forest model.

## Endpoint

`POST /property-valuations`

**Authentication:** Firebase Bearer ID token. Borrower role required.

## Request

```json
{
  "county": "Kilkenny",
  "floor_area": 120,
  "bedrooms": 3,
  "bathrooms": 2,
  "year_built": 2005,
  "property_type": "SEMI_DETACHED",
  "ber_rating": "B2"
}
```

All seven fields are required. Additional fields are rejected.

| Field | Validation |
|---|---|
| county | Any of the 26 Republic of Ireland counties |
| floor_area | Finite number greater than 0 (m²) |
| bedrooms | Integer ≥ 0 |
| bathrooms | Integer ≥ 0 |
| year_built | Integer between 1800 and 2030 |
| property_type | Supported category listed below |
| ber_rating | A1–A3, B1–B3, C1–C3, D1–D2, E1–E2, F, G |

County, property type and BER casing are normalised automatically. Boolean numeric inputs are rejected.

### Supported property types

| API value | RF model category |
|---|---|
| APARTMENT | Apartment |
| DETACHED | Detached |
| SEMI_DETACHED | Semi-D |
| TERRACED | Terrace |
| END_OF_TERRACE | End of Terrace |
| BUNGALOW | Bungalow |
| DUPLEX | Duplex |
| SITE | Site |
| TOWN_HOUSE | Townhouse |
| HOUSE | House |
| STUDIO | Studio |

Aliases such as `FLAT`, `END_OF_TERRACED`, `Semi-D`, `Terrace` and `Townhouse` are also accepted.

## Response

**200 OK**

```json
{
  "model": "rf",
  "prediction": 509479.25
}
```

The prediction is an indicative property market value in EUR.

## Error responses

| Status | Description |
|---|---|
| 401 | Missing or invalid Firebase token |
| 403 | Missing user profile or insufficient permissions |
| 422 | Invalid, missing or unexpected fields |
| 502 | AL-AI returned an error or invalid response |
| 503 | AL-AI unavailable or request timed out |

Clients should offer retry for 502 and 503 responses.

## Configuration

AL-Core calls `POST /api/v1/ml/predict/rf` on AL-AI with a 30-second HTTP timeout.

Configure the AL-AI service URL before starting AL-Core:

```powershell
$env:AI_SERVICE_URL = "http://localhost:8001"
```

The default URL is `http://localhost:5000`.

## Behaviour

The endpoint does not create applications, persist valuations, invoke underwriting or interact with the blockchain. Only property details are forwarded to AL-AI.

Existing mortgage application assessment and underwriting endpoints remain unchanged.

## Testing

```powershell
python -m pytest -q
```

Verified: 574 tests passed, with two existing warnings. Live local integration confirmed successful predictions, access restrictions, input validation and upstream failure handling.