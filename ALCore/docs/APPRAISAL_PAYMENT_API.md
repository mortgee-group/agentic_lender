# Appraisal fee — Stripe sandbox API

AL-Core owns payment creation, verification and the assessment gate. AL-Mobile
collects the card payment using Stripe; it never receives the server secret key
or sends card details to AL-Core. The application remains APPLIED during checkout.

## Configuration (AL-Core only)

- `STRIPE_SECRET_KEY`: test/sandbox secret or restricted key with PaymentIntent
  read/write access. Live keys are rejected.
- `STRIPE_PUBLISHABLE_KEY`: optional matching test publishable key. If omitted,
  AL-Mobile must configure its matching publishable key separately.
- `APPRAISAL_FEE_CENTS`: integer fee in euro cents; proposed demo default
  5000 (€50), configurable by the team. A payment's fee is frozen when reserved.

Keep secrets outside Git. Use the same sandbox/account for the lifetime of a
pending payment. No new Python dependency is needed: the Stripe REST API is
called through the existing httpx dependency. No real funds or applicant data.

Core pins PaymentIntent creation and retrieval to `Stripe-Version: 2026-12-16.endive`.
Creation sends only `allowed_payment_method_types[]=card` under the
[Endive contract](https://docs.stripe.com/changelog/endive/2026-09-30/removes-the-payment-method-types-parameter-from-payment-intents-and-setup-intents).
For sandbox verification after an idempotently replayed rejection, use a fresh
synthetic APPLIED application. Leave existing reservations and keys intact.

## Endpoints

All calls require `Authorization: Bearer <Firebase ID token>`. The POST
requests need no JSON body. The backend derives the application owner,
fee, currency and payment reference from trusted stored data.

| Method | Path | Access |
|---|---|---|
| POST | /applications/{application_id}/appraisal-payment | Owning borrower |
| POST | /applications/{application_id}/appraisal-payment/verify | Owning borrower |
| GET | /applications/{application_id}/appraisal-payment | Owner, assigned broker, underwriter |

### Initiate or resume checkout

Create the application using the existing loan submission endpoint, then call
POST appraisal-payment. Example HTTP 200 response for a payable intent:

```json
{
  "applicationId": "synthetic-app-001",
  "appraisalPaymentStatus": "PENDING",
  "appraisalFeeAmountCents": 5000,
  "currency": "eur",
  "appraisalPaymentId": "pi_example",
  "clientSecret": "pi_example_secret_example",
  "publishableKey": "pk_test_example"
}
```

Use the clientSecret with Android Stripe PaymentSheet and a matching test
publishable key (only returned if configured). The checkout uses card payments;
customer accounts, saved cards and live payments are out of scope. Never log the
clientSecret or persist it in application data. Repeated initiation resumes
the existing intent rather than creating another. If already PAID, or the
intent is processing, the endpoint can return status without checkout details:
do not present PaymentSheet in this case. A declined card can retry the same
intent. An intent cancelled at Stripe requires project administrator
reconciliation; no replacement intent is created automatically.

### Verify payment

After PaymentSheet returns, call POST appraisal-payment/verify. No payment
status, amount or intent ID is required from Android. AL-Core retrieves its
own stored PaymentIntent and verifies sandbox mode, application/reservation
binding, ID, currency, amount and received amount. Only succeeded with the
exact paid amount is recorded as PAID.

Example HTTP 200:

```json
{
  "applicationId": "synthetic-app-001",
  "appraisalPaymentStatus": "PAID",
  "appraisalFeeAmountCents": 5000,
  "currency": "eur",
  "appraisalPaymentId": "pi_example",
  "appraisalPaidAt": "2026-12-20T12:00:00Z"
}
```

PAID timestamps reflect backend verification. A successful UI callback alone
does not unlock assessment. If pending, retry verification with reasonable
backoff; repeat verification on reopening a pending application. The prototype
does not include a webhook, automatic refunds, disputes or cancellation
recovery. A verified payment is not subsequently downgraded by stale retries.
Do not perform refunds in the demonstration. Production needs signed webhook
handling and reconciliation.

GET appraisal-payment returns the stored status, never a client secret.
The application list/detail responses also include appraisalPaymentStatus,
appraisalFeeAmountCents, appraisalPaymentId and appraisalPaidAt. For unpaid
applications without a reserved fee, the payment status endpoint quotes the
configured fee; the application document's amount may be null.

## Statuses and errors

- UNPAID: no payment confirmed.
- PENDING: reserved, checkout incomplete or awaiting verification.
- FAILED: declined or Stripe-cancelled payment.
- PAID: verified successful sandbox payment.
- 401/403: authentication, role or ownership denied.
- 404: application does not exist.
- 409: invalid payment state, inconsistent evidence or missing intent.
- 502: Stripe rejected the request or returned an invalid response.
- 503: missing sandbox configuration, provider or database unavailable; retry.
- 422: invalid route input.

## Assessment gate

POST /applications/{application_id}/assess rejects unpaid, pending, failed and
incomplete payment evidence with HTTP 409. This check is applied after role,
broker assignment and lifecycle validation, before invoking AL-AI, and again
inside the valuation persistence transaction. AL-Web should use the payment
status to disable assessment, but the backend is the enforcement point.

Existing documents without payment fields default to UNPAID. No old evidence,
approvals, token records or audit hashes are rewritten. Previously persisted
assessments retain their evidence and can proceed through the existing
underwriting workflow; any new/repeated assessment requires payment.

## Integrity and testing

A Firestore transaction reserves the app-owned payment identity and amount.
A UUID-based Stripe idempotency key is reused for ambiguous creation retries
within 23 hours. If no intent ID was persisted and the reservation is old,
automatic creation stops for administrator reconciliation rather than risking
a duplicate intent after Stripe's idempotency period. Once bound, the same
intent is retrieved instead of recreated. No client can supply amount or
intent identity. Protect all user and payment fields from direct untrusted
Firestore writes; the backend assumes trusted Firebase IAM/rules.

Run from ALCore:

```powershell
python -m pytest tests/test_payments.py tests/test_appraisal_payment_gate.py tests/test_ai_integration.py tests/test_ai_persistence.py -v
python -m pytest -q
```

With a real sandbox account and matching Android publishable key, test an
owned synthetic application, declined and successful test payments, retry
after closing the app, and verify that the broker cannot assess before PAID.
The demonstration fee and actual Android UI integration remain subject to
team confirmation.
