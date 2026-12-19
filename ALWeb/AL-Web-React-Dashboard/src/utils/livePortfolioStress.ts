import type {PortfolioStressRow} from "../services/portfolioStress";

export function riskDistribution(rows:PortfolioStressRow[]){
 const riskBefore=[0,0,0,0,0], riskAfter=[0,0,0,0,0];
 let totalLoan=0;
 for(const row of rows){
  if(!Number.isInteger(row.original_risk_rating)||row.original_risk_rating<1||row.original_risk_rating>5||
     !Number.isInteger(row.stressed_risk_rating)||row.stressed_risk_rating<1||row.stressed_risk_rating>5)
   throw new Error("Invalid risk rating returned by AL-Core.");
  if(!Number.isFinite(row.principal)||row.principal<=0||![row.stressed_repayment,row.stressed_ltv,row.stressed_dti].every(n=>Number.isFinite(n)&&n>=0))
   throw new Error("Invalid scenario metrics returned by AL-Core.");
  riskBefore[row.original_risk_rating-1]++;
  riskAfter[row.stressed_risk_rating-1]++;
  totalLoan+=row.principal;
 }
 return {riskBefore,riskAfter,totalLoan};
}
