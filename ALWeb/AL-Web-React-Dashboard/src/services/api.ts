import {parseAppraisalPayment,type AppraisalPayment,type AppraisalPaymentStatus} from "../utils/appraisalPayment";
import { getFirebaseAuth } from "../firebase/firebase";
import type { PortalRole } from "../types/roles";
import {registrationProfilePayload} from "../utils/authProfile";

export const API_BASE_URL = (import.meta.env.VITE_API_BASE_URL ||
 "https://agentic-lender-525895646792.europe-west2.run.app").replace(/\/+$/, "");

export class ApiError extends Error {
 constructor(public status: number, public detail: string) {
  super(`AL-Core HTTP ${status}: ${detail}`);
  this.name = "ApiError";
 }
}
async function errorDetail(response: Response): Promise<string> {
 const body: unknown = await response.json().catch(() => null);
 if (body && typeof body === "object" && "detail" in body) {
  const detail = (body as { detail: unknown }).detail;
  if (typeof detail === "string") return detail;
  // FastAPI uses an array for Pydantic validation errors (HTTP 422).
  if (Array.isArray(detail)) {
   return detail.map(item => {
    if (!item || typeof item !== "object") return String(item);
    const issue = item as { loc?: unknown; msg?: unknown; type?: unknown };
    const location = Array.isArray(issue.loc) ? issue.loc.join(".") : "request";
    return `${location}: ${String(issue.msg ?? issue.type ?? "Validation error")}`;
   }).join("; ");
  }
 }
 return response.statusText || `HTTP ${response.status}`;
}
export async function coreRequest<T>(path: string, options: RequestInit = {}): Promise<T> {
 const user = getFirebaseAuth().currentUser;
 if (!user) throw new Error("Sign in to Firebase first.");
 const token = await user.getIdToken();
 const headers = new Headers(options.headers);
 headers.set("Authorization", `Bearer ${token}`);
 if (options.body && !headers.has("Content-Type")) headers.set("Content-Type", "application/json");
 const response = await fetch(`${API_BASE_URL}${path}`, {...options, headers});
 if (!response.ok) throw new ApiError(response.status, await errorDetail(response));
 return response.json() as Promise<T>;
}
export type CoreProfile = { uid: string; email: string; role: PortalRole; display_name: string; first_name?: string; last_name?: string; phone_number?: string | null };
export async function checkBackendHealth(): Promise<boolean> {
 const response = await fetch(`${API_BASE_URL}/health`);
 if (!response.ok) throw new ApiError(response.status, await errorDetail(response));
 const body = await response.json() as {status:string};
 return body.status === "ok";
}
export const verifyCoreAuthentication = () => coreRequest<{uid:string}>("/auth/me");
export const getCoreProfile = () => coreRequest<CoreProfile>("/users/me");
export const getCoreRoleAccess = (role: PortalRole) =>
 coreRequest<{uid:string;role:PortalRole;message:string}>(`/${role}/dashboard`);
/** AL-Core validates staff invitations and owns profile creation. */
export const createCoreProfile = (firstName: string, lastName: string, phoneNumber: string, role: PortalRole, invitationCode = "") =>
 coreRequest<CoreProfile>("/users/me", {
  method: "POST",
  body: JSON.stringify(registrationProfilePayload(firstName,lastName,phoneNumber,role,invitationCode)),
 });

/** Current AL-Core GET /applications response; fields may be null until AI analysis. */
export type CoreApplication = {
 applicationId: string;
 borrowerId: string;
 brokerId: string | null;
 property: {
  county: string;
  floor_area: number;
  bedrooms: number;
  bathrooms: number;
  year_built: number;
  property_type: string;
  ber_rating: string;
 };
 householdAnnualGrossIncome: number;
 existingDebtLiabilities: number;
 deposit: number;
 requestedMortgageTerm: number;
 sellerAskingPrice: number;
 requestedLoanAmount: number | null;
 approvedLoanAmount?: number | null;
 approvedAprBasisPoints?: number | null;
 interestRateConfirmed?: boolean;
 estimatedLTV: number | null;
 DTI?: number | null;
 riskTier: "Tier 1" | "Tier 2" | "Tier 3" | "Tier 4" | "Tier 5" | null;
 approvalLikelihood: "High" | "Medium" | "Low" | null;
 lifecycleStatus: "APPLIED" | "AI_DELIBERATED" | "UNDERWRITER_APPROVED" | "FUNDED" | "CLOSED";
 appraisalPaymentStatus?: AppraisalPaymentStatus;
 appraisalFeeAmountCents?: number | null;
 appraisalPaymentId?: string | null;
 appraisalPaidAt?: string | null;
 underwriterDecision?: "APPROVED" | "REJECTED" | null;
 decidedBy?: string | null;
 decidedAt?: string | null;
 createdAt: string;
 updatedAt: string;
 submittedAt: string | null;
};
export async function getCoreApplications(): Promise<CoreApplication[]> {
 const data = await coreRequest<unknown>("/applications");
 if (!Array.isArray(data)) throw new Error("AL-Core returned an unexpected applications format (expected an array).");
 return data as CoreApplication[];
}

/** Fields required by AL-Core LoanApplicationCreate (current main). */
export type CoreApplicationCreate = {
 householdAnnualGrossIncome: number;
 existingDebtLiabilities: number;
 deposit: number;
 requestedMortgageTerm: number;
 sellerAskingPrice: number;
 property: {
  county: string;
  floor_area: number;
  bedrooms: number;
  bathrooms: number;
  year_built: number;
  property_type: "APARTMENT"|"DETACHED"|"SEMI_DETACHED"|"TERRACED"|"BUNGALOW"|"TOWN_HOUSE"|"COMMERCIAL"|"OTHER";
  ber_rating: "A1"|"A2"|"A3"|"B1"|"B2"|"B3"|"C1"|"C2"|"C3"|"D1"|"D2"|"E1"|"E2"|"F"|"G"|"EXEMPT";
 };
};
export const createCoreApplication = (data: CoreApplicationCreate) =>
 coreRequest<{applicationId:string;message:string}>("/applications",{
  method:"POST",body:JSON.stringify(data),
 });

/** Fetch one application using AL-Core's own record-level permission check. */
export const getCoreApplication = (applicationId: string) =>
 coreRequest<CoreApplication>(`/applications/${encodeURIComponent(applicationId)}`);

/** Read-only server-owned appraisal status. No payment initiation or checkout secrets in AL-Web. */
export async function getAppraisalPaymentStatus(applicationId:string):Promise<AppraisalPayment>{
 return parseAppraisalPayment(await coreRequest<unknown>(`/applications/${encodeURIComponent(applicationId)}/appraisal-payment`),applicationId);
}

/** Persisted assessment evidence; older valuation records may omit metrics. */
export type CollateralEvidence = {
 applicationId: string;
 valuationId: string;
 assessedAt: string | null;
 predicted_value: number | null;
 overvaluation_pct: number | null;
 ltv: number | null;
 dti: number | null;
 stress_tested_repayment: number | null;
 max_borrowing_capacity: number | null;
 ecb_benchmark_rate: number | null;
 stress_test_rate: number | null;
};
export const getCollateralEvidence = (applicationId: string) =>
 coreRequest<CollateralEvidence>(`/applications/${encodeURIComponent(applicationId)}/collateral-assessment`);

/** The AL-Core AI routes forward responses from AL-AI.
 * The assessment response is a valuation/affordability estimate; the
 * underwriting response contains a decision and detailed audit output.
 */
export type AssessmentResponse = {
 predicted_value: number;
 overvaluation_pct: number;
 ltv: number;
 dti: number;
 stress_tested_repayment: number;
 max_borrowing_capacity: number;
};
export type UnderwritingResponse = {
 applicationId: string;
 decision: string;
 rationale: string;
 ltv: number;
 dti: number;
 risk_rating: number;
 conditions: string[];
 credit_memo: string;
 agent_trails: string | unknown[];
 agent_outputs: Record<string, unknown>;
 estimatedLTV: number;
 DTI: number;
 approvalLikelihood: "High" | "Medium" | "Low";
 riskTier: "Tier 1" | "Tier 2" | "Tier 3" | "Tier 4" | "Tier 5";
 lifecycleStatus: string;
};
/** These calls can persist AI results in Firestore; only invoke on direct user action. */
export const requestCoreAssessment = (applicationId: string) =>
 coreRequest<AssessmentResponse>(`/applications/${encodeURIComponent(applicationId)}/assess`,{method:"POST"});
export const requestCoreUnderwriting = (applicationId: string) =>
 coreRequest<UnderwritingResponse>(`/applications/${encodeURIComponent(applicationId)}/underwrite`,{method:"POST"});

/** Human decision: backend enforces the Underwriter role and AI_DELIBERATED state. */
export type HumanDecision = "APPROVED" | "REJECTED";
export type HumanDecisionResponse = {
 applicationId: string;
 underwriterDecision: HumanDecision;
 lifecycleStatus: CoreApplication["lifecycleStatus"];
 decidedBy: string;
 decidedAt: string;
};
/** Fixed development rate from AL-Core PR #35; no read endpoint exists yet. */
export const DEVELOPMENT_MORTGAGE_RATE_BPS = 400;
export const displayRate = (basisPoints: number) => `${(basisPoints / 100).toFixed(2)}%`;

/** Approvals require explicit rate confirmation; rejections do not. */
export const submitHumanDecision = (applicationId: string, decision: HumanDecision, confirmInterestRate = false) =>
 coreRequest<HumanDecisionResponse>(`/applications/${encodeURIComponent(applicationId)}/decision`,{
  method: "PATCH", body: JSON.stringify({decision,confirmInterestRate:decision==="APPROVED"&&confirmInterestRate}),
 });

/** Retrieve the exact persisted AI response. Unlike POST /underwrite, this is read-only. */
export const getSavedCoreUnderwriting = (applicationId: string) =>
 coreRequest<UnderwritingResponse>(`/applications/${encodeURIComponent(applicationId)}/ai-decision`);
