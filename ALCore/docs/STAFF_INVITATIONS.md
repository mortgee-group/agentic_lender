# Staff Invitation Registration

## Endpoint

`POST /users/me`

Requires a valid Firebase ID token.

### Request

```json
{
  "first_name": "Test",
  "last_name": "User",
  "role": "broker",
  "invitation_code": "<private invitation code>"
}
```

Supported roles: `borrower`, `broker`, `underwriter`.

The invitation code is optional for borrower registration and mandatory
for staff registration.

## Configuration

AL-Core validates staff invitations against server-side environment variables:

- `BROKER_INVITATION_CODE`
- `UNDERWRITER_INVITATION_CODE`

Codes must be distinct and at least 32 characters long.
Actual codes must not be committed to Git or embedded in frontend code.

## Responses

| Status | Description |
|---|---|
| 201 | Profile successfully created |
| 401 | Missing or invalid authentication |
| 403 | Missing or invalid staff invitation |
| 409 | Profile already exists |
| 422 | Invalid request payload |

## Frontend Integration

ALWeb creates the Firebase Authentication account, obtains the ID token and submits the profile registration request.

If registration fails after Firebase account creation, the user must be able to retry profile creation using their existing authenticated account.

Invitation codes are never persisted in Firestore or returned in successful API responses. Existing profiles cannot be overwritten through registration.

Borrower registration remains unchanged for ALMobile.

## Limitations

Reusable private invitation codes are intended for the university development environment only. A production implementation should use expiring, single-use invitations.

Firestore security rules must prevent unauthorised direct role modification.