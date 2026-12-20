# AL-Web appraisal payment status

Depends on AL-Core PR #71 and Android sandbox checkout. Do not merge/deploy until the team has configured/tested the connected payment workflow.

AL-Web uses authenticated GET /applications/{application_id}/appraisal-payment for the selected application. It presents the fee quoted by AL-Core, status and verified time. Borrowers initiate and verify payment via Android; AL-Web does not create PaymentIntents, handle cards or receive Stripe checkout secrets.

The broker's Run property assessment button is enabled only for an APPLIED application with a matching, complete PAID response. Refresh after payment. A fresh GET precedes the assessment POST; AL-Core checks permissions and payment evidence again before assessment and within persistence. Network errors, missing evidence, legacy UNPAID records and mismatches block new assessments. Already persisted valuations and AI underwriting remain available through their existing workflow.

## Acceptance checks (not executed live)

- Unpaid, pending and failed status shown; broker assessment disabled.
- Successful Android sandbox checkout verified by AL-Core; refresh displays PAID, amount and verification time, enables assessment.
- Direct unpaid assessment request rejected with 409 by AL-Core.
- Missing or denied status request disables assessment, with readable error.
- Missing legacy fields remain unpaid; existing persisted evidence is not changed.
- Underwriter can continue underwriting an already-assessed record; payment does not independently gate underwriting.
- All three roles can read only the payment status they are authorised to view.
- Rerun focused tests and production build. See [AL-Core payment API](../../../ALCore/docs/APPRAISAL_PAYMENT_API.md).
