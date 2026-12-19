# Saved collateral assessment dossier

AL-Web uses authenticated `GET /applications/{application_id}/collateral-assessment`.
Only the assigned broker or an underwriter may read it; the server checks application ownership before accessing the exact valuation document referenced by `valuationId`. A missing application or referenced assessment returns 404; an unauthorized role or assignment returns 403.

The response contains application/valuation IDs, assessment timestamp, saved ML prediction and optional numeric AL-AI assessment metrics (LTV, DTI, overvaluation, monthly stressed repayment, maximum borrowing estimate, ECB benchmark and stress-test rates). The existing `POST /applications/{id}/assess` transaction now saves these whitelisted metrics as `assessmentMetrics` in newly created valuation records. Existing valuation and tokenization records are never migrated or rewritten. Historical references without metrics show the prediction and unavailable metrics; records without an exact reference return 404 rather than choosing an arbitrary historical valuation.

The dossier calculates asking-price difference, ML-based LTV and the indicative annual debt-service breakdown from saved figures. It displays the separate stored underwriting DTI and does not invent a current rate or repeat an assessment on read. AL-AI interprets existingDebtLiabilities as annual debt service. A zero income does not yield a meaningful DTI; the UI marks it unavailable. A rounding difference is possible because the repayment output is rounded.

## Verification

- Deploy matching AL-Core and AL-Web versions. From a fictional assigned borrower application, use the existing workflow to run assessment, then open the dossier. Check valuation, signed asking-price difference, ML LTV, gross income, annual existing debt service, stressed rate and repayment. Refresh and verify values survive reload.
- Open an existing legacy valuation; missing fields should remain unavailable. For an APPLIED application only, the broker can explicitly rerun assessment via the live workflow if appropriate. Never rerun or alter committed historical evidence.
- Check zero income, zero existing debt, denied unassigned broker, borrower role, underwriter, missing valuation and unavailable endpoint.
- Run `python -m pytest tests/test_collateral_assessment.py tests/test_ai_persistence.py` from ALCore (configured Firebase test environment).
- Run `npm ci && npm run build` from ALWeb/AL-Web-React-Dashboard.
