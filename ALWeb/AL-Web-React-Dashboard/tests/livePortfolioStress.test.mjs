import {test} from "node:test";
import assert from "node:assert/strict";
import {riskDistribution} from "../src/utils/livePortfolioStress.ts";
const row=(before,after,principal)=>({original_risk_rating:before,stressed_risk_rating:after,principal,stressed_repayment:1000,stressed_dti:35,stressed_ltv:90});
test("counts all risk ratings and sums tested principal",()=>{
 assert.deepEqual(riskDistribution([row(1,2,200000),row(3,5,300000)]),{
  riskBefore:[1,0,1,0,0],riskAfter:[0,1,0,0,1],totalLoan:500000
 });
});
test("empty portfolio is zero",()=>{
 assert.deepEqual(riskDistribution([]),{riskBefore:[0,0,0,0,0],riskAfter:[0,0,0,0,0],totalLoan:0});
});
test("rejects invalid risk and metrics",()=>{
 assert.throws(()=>riskDistribution([row(0,5,10000)]));
 assert.throws(()=>riskDistribution([row(1,5,NaN)]));
});
