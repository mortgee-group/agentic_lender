# Manual staff account provisioning (assignment development environment)

Public POST /users/me requires a verified Firebase ID token, accepts only the borrower role, and uses the token UID/email to create a new profile. Broker and underwriter requests are rejected with HTTP 403 before any write. Existing staff profiles stay unchanged. Firestore create semantics prevent self-registration from replacing an existing profile.

## Authorised project administrator only

1. Open the **correct shared development Firebase project**. Confirm Email/Password authentication is enabled.
2. In Authentication > Users, find the staff member's existing account or create a fictional development account. Use a unique email and securely communicate access; never commit or share credentials in Git, Jira or chat.
3. Copy its Firebase UID and verify its email. In Firestore > Data, open the users collection. If a valid staff profile already exists, preserve it. For a new staff profile create a document whose ID is the exact UID (not an automatically generated ID).
4. Set these fields using the real UID/email from that development account, fictional names, and the intended staff role. Example only:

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

Use the actual current UTC creation/update values as ISO strings (AL-Core writes JSON serialised datetimes); use the string role **broker** or **underwriter**, not a Firebase custom claim. Only grant the least required role. Do not change a real borrower profile to staff merely for testing.
5. Sign in via AL-Web using the staff account. Verify GET /users/me returns the exact UID and role; verify the correct dashboard and API connection status. Verify unrelated role endpoints are rejected.
6. Review existing development staff profiles and remove unauthorised or abandoned accounts/roles through an approved administrator process. Confirm a fresh borrower cannot create staff profiles and authentication-only accounts cannot access staff workspaces.

## Security assumptions and tests

The deployment must enforce Firestore security rules/IAM that prevent untrusted clients from creating or changing user documents/roles directly; AL-Core writes using its authorised service identity. Rules live in the Firebase environment and are not changed by this PR. Review existing profiles created during earlier development and restrict the Firebase Console/project IAM to trusted administrators. Existing staff roles are not automatically revoked. This prototype is not suitable for real customer data.

- Backend tests: `python -m pytest tests/test_users.py tests/test_role_endpoints.py -v`; check privileged registration returns 403 without any write, borrower creation returns 201, repeated creation returns 409 and existing staff can sign in.
- Web tests: `node --experimental-strip-types --test tests/authProfile.test.mjs`, `npm ci && npm run build`; verify no demo role is accepted on missing profile, borrower recovery only after explicit user action, all three legitimate roles and refresh/logout.
- Android already sends role borrower on profile creation; verify registration and existing sessions against the updated backend. Deploy AL-Core and AL-Web together for live validation.
