# Borrower feedback API

Both endpoints require a Firebase Bearer ID token and a borrower profile.
Only the supplied fields below are accepted.

## POST /support-requests

Request:
```json
{"subject": "Login issue", "message": "Unable to open the dashboard."}
```

Subject: 1–120 characters. Message: 1–2000 characters.

HTTP 201:
```json
{"requestId": "example-id", "status": "SUBMITTED", "createdAt": "2026-12-19T10:00:00Z"}
```

## POST /reviews

Request:
```json
{"rating": 5, "comment": "Easy to use."}
```

Rating: integer 1–5. Comment: optional (omit or null if absent), 1–1000
characters when provided. Text is trimmed before validation.

HTTP 201:
```json
{"reviewId": "example-id", "rating": 5, "createdAt": "2026-12-19T10:00:00Z"}
```

## Errors

- 401: missing or invalid Firebase authentication.
- 403: missing profile or non-borrower role.
- 422: invalid, missing or unexpected fields.
- 503: persistence unavailable; offer retry (a previous submission may have succeeded).

## Persistence and scope

Firestore collections: `supportRequests` and `reviews`. The backend assigns
document IDs, borrower identity and creation time. Submissions are separate
from applications. No public review list, automated ticket resolution or
staff management endpoint is provided. Each successful submission creates
a new record; do not automatically retry uncertain requests. Do not include
credentials, financial documents or sensitive personal information in free text.

Firestore client rules must prevent unauthorised direct access to both collections.
Backend tests mock Firestore; live integration uses synthetic data.
