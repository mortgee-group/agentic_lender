# API Contract & Transport Inventory

## 1. Overview
This document catalogs the public HTTP API contracts, endpoints, query parameters, DTO schemas, and serialization rules utilized by the AL-Mobile application.

## 2. Base Configuration
- **Base URL**: Injected via `BuildConfig.API_BASE_URL` (configured securely in Gradle build scripts with mandatory HTTPS validation).
- **Transport**: Retrofit `2.11.0` + OkHttp `4.12.0`.
- **Serialization**: Moshi `1.15.2` with Kotlin JSON adapter factory (`KotlinJsonAdapterFactory`).

## 3. Endpoints

### 3.1 Get Properties List
- **Method & Path**: `GET /api/v1/properties`
- **Authentication**: Unauthenticated (Public guest access).
- **Query Parameters**:
  - `page`: `Int` (Default: `1`)
  - `pageSize`: `Int` (Default: `20`)
  - `sort`: `String?` (Default: `"createdAt,desc"`)
  - `query`: `String?` (Optional search query)
- **Response Schema (`CatalogueListResponseDto`)**:
  ```json
  {
    "properties": [
      {
        "id": "string",
        "title": "string",
        "summary": "string?",
        "description": "string?",
        "price": 0.0,
        "currency": "string",
        "imageUrl": "string?",
        "category": "string?",
        "isAvailable": true,
        "location": "string?",
        "propertySizeSqm": 0.0,
        "bedrooms": 0,
        "propertyType": "string?",
        "berRating": "string?",
        "createdAt": "string?",
        "updatedAt": "string?"
      }
    ],
    "page": 1,
    "pageSize": 20,
    "totalCount": 0,
    "hasMore": false
  }
  ```

### 3.2 Get Property Detail
- **Method & Path**: `GET /api/v1/properties/{id}`
- **Authentication**: Unauthenticated (Public guest access).
- **Path Parameter**: `id`: `String`
- **Response Schema (`CatalogueItemDto`)**: Single property listing object matching the schema above.

### 3.3 Create User Profile
- **Method & Path**: `POST /users/me`
- **Authentication**: Bearer Token (`Authorization: Bearer <firebase_id_token>`)
- **Status Code**: `201 Created`
- **Request Schema (`CreateProfileRequest` / `UserProfileCreate`)**:
  ```json
  {
    "role": "string?",
    "first_name": "string?",
    "last_name": "string?",
    "phone_number": "string?",
    "display_name": "string?"
  }
  ```
- **Response Schema (`UserProfileDto`)**:
  ```json
  {
    "uid": "string",
    "email": "string",
    "role": "string?",
    "display_name": "string?",
    "first_name": "string?",
    "last_name": "string?",
    "phone_number": "string?",
    "createdAt": "string?",
    "updatedAt": "string?"
  }
  ```

### 3.4 Get User Profile
- **Method & Path**: `GET /users/me`
- **Authentication**: Bearer Token (`Authorization: Bearer <firebase_id_token>`)
- **Status Code**: `200 OK`
- **Response Schema (`UserProfileDto`)**: Same as above.

### 3.5 Submit Mortgage Loan Application
- **Method & Path**: `POST /applications`
- **Authentication**: Bearer Token (`Authorization: Bearer <firebase_id_token>`). The authenticated ALCore user profile must have role `borrower`.
- **Transport Policy**: Single-use HTTP body (`RequestBody.isOneShot() == true`), redirects disabled (`followRedirects(false)`, `followSslRedirects(false)`), automatic connection retries disabled (`retryOnConnectionFailure(false)`), and executed via `PrivateTokenSeam.executePrivate(entryKey, isMutation = true)`.
- **Status Code**: `201 Created`
- **Request Schema (`CreateLoanRequest` & nested `LoanPropertyDto`)**:
  All 6 top-level keys and all 7 nested `property` keys are required:
  ```json
  {
    "householdAnnualGrossIncome": 75000.0,
    "existingDebtLiabilities": 10000.0,
    "deposit": 70000.0,
    "requestedMortgageTerm": 30,
    "sellerAskingPrice": 350000.0,
    "property": {
      "county": "Kilkenny",
      "floor_area": 115.0,
      "bedrooms": 3,
      "bathrooms": 2,
      "year_built": 2005,
      "property_type": "SEMI_DETACHED",
      "ber_rating": "B2"
    }
  }
  ```
- **Request Field Validation Rules**:
  - `householdAnnualGrossIncome`: `Double >= 0.0` (plain euro amount with up to 2 decimal places; `0` is valid).
  - `existingDebtLiabilities`: `Double >= 0.0` (explicit Yes/No choice in client; `No` submits `0.0`, `Yes` submits entered amount `>= 0.0`).
  - `deposit`: `Double >= 0.0` and strictly less than `sellerAskingPrice` (`deposit < sellerAskingPrice`).
  - `requestedMortgageTerm`: `Int` in `1..40` (years).
  - `sellerAskingPrice`: `Double > 0.0`.
  - `property.county`: `String` (trimmed, minimum length 1).
  - `property.floor_area`: `Double > 0.0` (finite positive area in m²).
  - `property.bedrooms`: `Int >= 0` (`0` is valid for a studio).
  - `property.bathrooms`: `Int >= 0` (`0` is valid).
  - `property.year_built`: `Int` in `1800..2030` inclusive.
  - `property.property_type`: Enum string in `APARTMENT`, `DETACHED`, `SEMI_DETACHED`, `TERRACED`, `BUNGALOW`, `TOWN_HOUSE`, `COMMERCIAL`, `OTHER`.
  - `property.ber_rating`: Required enum string in `A1`, `A2`, `A3`, `B1`, `B2`, `B3`, `C1`, `C2`, `C3`, `D1`, `D2`, `E1`, `E2`, `F`, `G`, `EXEMPT`.
- **Response Schema (`CreateLoanReceipt`)**:
  ```json
  {
    "applicationId": "application-001",
    "message": "Mortgage application created successfully"
  }
  ```
  *(Note: Only an HTTP `201` with a non-blank `applicationId` is treated as a confirmed creation receipt.)*

## 4. Error Mapping Rules

### 4.1 Property Catalogue (`CatalogueError`)
- **HTTP 404**: Mapped to `CatalogueError.NotFound`
- **HTTP 400 / 422**: Mapped to `CatalogueError.InvalidQuery`
- **HTTP 5xx / IOException**: Mapped to `CatalogueError.NetworkError`
- **JSON Parsing Exceptions**: Mapped to `CatalogueError.ParseError`

### 4.2 Mortgage Loan Application (`LoanSubmitResult`)
- **HTTP 201 (with non-blank `applicationId`)**: Mapped to `LoanSubmitResult.Created(id)`
- **HTTP 401**: Thrown as `HttpException(401)` inside `PrivateTokenSeam.executePrivate(..., isMutation = true)` to trigger active session invalidation; mapped to `LoanSubmitResult.SignInRequired`
- **HTTP 403**: Missing profile or disallowed role (`!= borrower`); mapped to `LoanSubmitResult.Forbidden`
- **HTTP 422**: FastAPI validation error payload decoded via `decodeLoanValidation`:
  - Matches `detail[].loc` entries of shape `["body", "<topKey>"]` or `["body", "property", "<leafKey>"]` to `LoanField.path`.
  - Matches root model error `loc == ["body"]`, `type == "value_error"`, and `msg == "Value error, Deposit must be less than the property asking price"` to `LoanField.DEPOSIT`.
  - Sets `other = true` for any unrecognized location, empty `detail`, or malformed payload; mapped to `LoanSubmitResult.Invalid(fields, other)`.
- **HTTP 503 (with exact `{"detail": "No brokers are currently available"}`)**: Pre-write rejection from `select_least_busy_broker`; mapped to `LoanSubmitResult.NoBroker` (retains draft and allows manual retry).
- **Preflight Token Failure (`PrivateTokenException.TokenFetchFailed`)**: No HTTP request dispatched; mapped to `LoanSubmitResult.NotSent` (retains draft and allows manual retry).
- **Stale / Missing Session (`PrivateTokenException.StaleSession` or `NoActiveSession`)**: Mapped to `LoanSubmitResult.Stale`.
- **Ambiguous Write / Unconfirmed Outcomes**: HTTP `200`, HTTP `201` with blank/missing `applicationId`, HTTP `3xx` redirects, generic `503` or `5xx` gateway errors, post-dispatch `IOException`, or JSON decoding errors are mapped to `LoanSubmitResult.Unconfirmed` (disables automatic or in-place resubmission to prevent duplicate application creation).

