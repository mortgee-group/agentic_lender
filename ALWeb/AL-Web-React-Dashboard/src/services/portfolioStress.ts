import {coreRequest} from "./api";

export type PortfolioScenario={
 current_rate_pct:number;rate_shock_bps:number;property_drop_pct:number;
};
export type PortfolioStressRow={
 applicationId:string;county:string;principal:number;
 stressed_repayment:number;stressed_dti:number;stressed_ltv:number;
 original_risk_rating:number;stressed_risk_rating:number;
 verdict:"AFFORDABLE"|"MARGINAL"|"UNAFFORDABLE";
};
export type PortfolioStressResponse=PortfolioScenario&{
 accessibleCount:number;activeCount:number;excludedClosedCount:number;
 skipped:{applicationId:string;reason:string}[];
 summary:{total:number;become_unaffordable:number;ltv_breaches_90:number;ltv_breaches_100:number};
 results:PortfolioStressRow[];
};
export const runCorePortfolioStress=(scenario:PortfolioScenario)=>
 coreRequest<PortfolioStressResponse>("/portfolio/stress-test",{method:"POST",body:JSON.stringify(scenario)});
