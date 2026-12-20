# Staff Invitation Registration

## Endpoint

`POST /users/me`

Requires a valid Firebase ID token.

## Registration

```json
{
  "first_name": "Test",
  "last_name": "User",
  "role": "broker",
  "invitation_code": "broker_code"
}
```

## Demonstration invitation codes

| Role | Invitation code |
|---|---|
| Borrower | Not required |
| Broker | `broker_code` |
| Underwriter | `underwriter_code` |

Codes are validated by AL-Core before creating the Firestore profile.
No environment configuration is required.

## Responses

| Status | Description |
|---|---|
| 201 | Profile created |
| 401 | Invalid or missing authentication |
| 403 | Invalid or missing staff invitation |
| 409 | Profile already exists |
| 422 | Invalid request |

## Limitations

Hardcoded invitation codes are used solely for the demonstration with synthetic data.

Anyone who knows the codes can register a privileged account. Production use would require administrator-issued, secure, single-use and expiring invitations.