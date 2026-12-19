/** UI roles obtained exclusively from verified AL-Core user profiles. */
export type PortalRole = "borrower" | "broker" | "underwriter";
export const roleLabel = (role: PortalRole) =>
 role === "borrower" ? "Borrower" : role === "broker" ? "Mortgage Broker" : "Underwriting Officer";
