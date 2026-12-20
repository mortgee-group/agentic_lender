import test from "node:test";
import assert from "node:assert/strict";
import {parseAppraisalPayment,canRunAssessment} from "../src/utils/appraisalPayment.ts";
const base={applicationId:"demo",appraisalPaymentStatus:"PAID",appraisalFeeAmountCents:5000,currency:"eur",appraisalPaymentId:"pi_example",appraisalPaidAt:"2026-12-20T07:00:00Z"};
test("verified paid application allows only assigned broker UI at APPLIED",()=>{
 const p=parseAppraisalPayment(base,"demo");
 assert.equal(canRunAssessment("broker","APPLIED",p,"demo",true),true);
 for(const role of ["borrower","underwriter"])assert.equal(canRunAssessment(role,"APPLIED",p,"demo",true),false);
 for(const lifecycle of ["AI_DELIBERATED","UNDERWRITER_APPROVED","FUNDED","CLOSED"])assert.equal(canRunAssessment("broker",lifecycle,p,"demo",true),false);
});
test("unpaid, pending and failed states do not allow assessment",()=>{
 for(const status of ["UNPAID","PENDING","FAILED"]){
  const p=parseAppraisalPayment({...base,appraisalPaymentStatus:status,appraisalPaymentId:null,appraisalPaidAt:null},"demo");
  assert.equal(canRunAssessment("broker","APPLIED",p,"demo",true),false);
 }
});
test("missing status, refreshing state and stale application fail closed",()=>{
 const p=parseAppraisalPayment(base,"demo");
 assert.equal(canRunAssessment("broker","APPLIED",null,"demo",true),false);
 assert.equal(canRunAssessment("broker","APPLIED",p,"demo",false),false);
 assert.equal(canRunAssessment("broker","APPLIED",p,"another",true),false);
});
test("invalid or incomplete response rejected",()=>{
 for(const override of [{applicationId:"wrong"},{appraisalPaymentStatus:"unknown"},{appraisalFeeAmountCents:null},{appraisalFeeAmountCents:49},{appraisalFeeAmountCents:50.5},{currency:"usd"},{appraisalPaymentId:null},{appraisalPaymentId:"wrong"},{appraisalPaidAt:null},{appraisalPaidAt:"not-a-date"}])
  assert.throws(()=>parseAppraisalPayment({...base,...override},"demo"));
 assert.throws(()=>parseAppraisalPayment(null,"demo"));
});
test("read-only projection excludes checkout secrets",()=>{
 const p=parseAppraisalPayment({...base,clientSecret:"example",publishableKey:"example"},"demo");
 assert.equal("clientSecret" in p,false);assert.equal("publishableKey" in p,false);
});
