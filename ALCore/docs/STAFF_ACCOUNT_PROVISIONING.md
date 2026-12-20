# Staff Account Provisioning

## Standard Registration

Staff accounts can be registered through AL-Web using Firebase Authentication and the AL-Core profile registration endpoint.

`POST /users/me` requires a verified Firebase ID token and derives the user's UID and email from that token.

| Role | Demonstration invitation code |
|---|---|
| Borrower | Not required |
| Broker | `broker_code` |
| Underwriter | `underwriter_code` |

Staff registration requires a valid invitation matching the requestedrole.
Incorrect or missing invitations return HTTP 403 before any profile is created.

Existing profiles cannot be overwritten through registration.

See [Staff invitations](STAFF_INVITATIONS.md) for the API contract.

## Alternative Manual Provisioning

Authorised project administrators can still provision staff accounts
manually when required.

1. Open the correct shared development Firebase project.
2. Create or locate the account in Firebase Authentication.
3. Copy its Firebase UID and verified account email.
4. Create a document in the Firestore `users` collection using the
   Firebase UID as the document ID.
5. Populate the profile with the appropriate staff role.

Example profile:

```json
{
  "uid": "FIREBASE_UID",
  "email": "fictional-staff@example.com",
  "role": "underwriter",
  "display_name": "Test Underwriter",
  "first_name": "Test",
  "last_name": "Underwriter",
  "phone_number": null,
  "createdAt": "2026-12-19T12:00:00Z",
  "updatedAt": "2026-12-19T12:00:00Z"
}
```

Use the actual account UID, email and current UTC timestamps.
Preserve existing valid profiles and grant only the required role.

## Security Requirements

- Firebase Authentication is mandatory for protected endpoints.
- AL-Core validates registration roles and applies role-based access.
- Firestore rules and project IAM must prevent unauthorised direct creation or modification of user profiles and roles.
- Existing staff profiles should be reviewed periodically.
- Fixed invitation codes are intended exclusively for the demonstration using synthetic data.
- Production registration would require secure administrator-issued, expiring and single-use invitations.

## Verification

Run the backend registration and permission tests:

```powershell
python -m pytest tests/test_users.py tests/test_role_endpoints.py tests/test_staff_invitations.py -v
```

Verify:

- Successful borrower registration without an invitation.
- Successful broker and underwriter registration with matching codes.
- Rejection of missing, incorrect or mismatched invitations.
- Prevention of existing profile replacement.
- Correct dashboard and application access permissions.
- Existing staff accounts remain functional.
- AL-Mobile borrower registration remains unchanged.

Live AL-Web registration integration must also be verified.