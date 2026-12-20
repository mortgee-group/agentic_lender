# Application lifecycle: funding and closure

AL-Core supports `APPLIED` → `AI_DELIBERATED` → `UNDERWRITER_APPROVED` →
`FUNDED` → `CLOSED`. Rejection still transitions from `AI_DELIBERATED` to
`CLOSED`. Approval triggers tokenization but does not itself fund the loan.

## Endpoints

Both endpoints require a Firebase Bearer ID token and an underwriter profile.
No request body is required; AL-Core determines all amounts, actors and timestamps.

- `POST /applications/{application_id}/fund`: requires human approval,
  `UNDERWRITER_APPROVED`, and an existing `COMPLETED` tokenization record
  belonging to the application. Records `FUNDED`, `fundedAmount` (EUR),
  `fundedAt`, `fundedBy`, `fundingMode: SIMULATED` and `updatedAt`.
- `POST /applications/{application_id}/close`: requires an approved,
  simulated funded application. Records `CLOSED`, `closedAt`, `closedBy`,
  `closureReason: SIMULATED_SETTLEMENT` and `updatedAt`.

Both return HTTP 200 with the application ID and transition metadata.
HTTP 401/403 indicate authentication/authorisation failure, 404 indicates a
missing application, and 409 indicates unmet prerequisites or a repeated action.
Refresh the application after a successful operation or a conflict.

`GET /applications/{application_id}` and `GET /applications` expose the new
optional fields alongside `lifecycleStatus`. Existing rejection behaviour is unchanged.

## Integrity and scope

Firestore transactions recheck state before writing. Funding uses the stored
approved amount and confirmed tokenization record, comparing the original
principal commitment where available. Legacy completed tokenization records
without a commitment are accepted. Funding does not perform a fresh blockchain
verification; use the existing audit verification endpoint for that purpose.
Neither operation changes the loan token, committed lending evidence or audit hash.
No real money is transferred and no repayment is processed. The separate
Stripe sandbox appraisal fee is verified before new assessments while the
application remains APPLIED. See [Appraisal payment API](APPRAISAL_PAYMENT_API.md).
