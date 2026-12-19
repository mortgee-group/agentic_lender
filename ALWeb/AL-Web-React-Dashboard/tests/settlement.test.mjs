import test from "node:test";
import assert from "node:assert/strict";
import {parseToken,parseAudit,verifiedToken,eligibleAction,sameActionEvidence,validateActionResult} from "../src/utils/settlement.ts";
const app={applicationId:"test-a",updatedAt:"2026-01-01",underwriterDecision:"APPROVED",lifecycleStatus:"UNDERWRITER_APPROVED",approvedLoanAmount:280000};
const token={applicationId:"test-a",status:"COMPLETED",tokenId:1,chainId:31337,transactionHash:"0xTx",contractAddress:"0xContract",auditHash:"0xHash"};
const checks=Object.fromEntries(["recomputedHashMatchesStored","recomputedHashMatchesOnChain","storedHashMatchesOnChain","chainIdMatches","contractAddressMatches","applicationTokenMatches","transactionReceiptMatches","eventAuditHashMatches","principalMatches","aprMatches","termMatches","borrowerIdentifierMatches"].map(x=>[x,true]));
const audit={applicationId:"test-a",status:"VERIFIED",tokenId:1,chainId:31337,transactionHash:"0xTx",contractAddress:"0xContract",storedAuditHash:"0xHash",onChainAuditHash:"0xHash",recomputedAuditHash:"0xHash",eventAuditHash:"0xHash",checks,verifiedAt:"2026-01-01"};
const loaded=value=>({state:"loaded",value});
const missing={state:"missing",message:"Not found"};
const error={state:"error",message:"Unavailable"};
const snap=(application=app,t=loaded(token),a=loaded(audit))=>({application,token:t,audit:a});
test("approved loan with complete matching verification is eligible to fund, with a nonzero token ID",()=>{assert.equal(eligibleAction(snap()),"fund");assert.equal(verifiedToken(token,audit),true);assert.equal(verifiedToken({...token,tokenId:0},{...audit,tokenId:0}),false);});
test("unapproved, rejected, closed, and already funded records cannot be funded",()=>{
 for(const a of [{...app,underwriterDecision:null},{...app,underwriterDecision:"REJECTED"},{...app,lifecycleStatus:"CLOSED"},{...app,fundedAt:"2026-01-01"},{...app,approvedLoanAmount:0}])assert.equal(eligibleAction(snap(a)),null);
});
test("missing token may be retried only when audit agrees; pending recovery is explicit; read errors do not enable mint",()=>{
 assert.equal(eligibleAction(snap(app,missing,loaded({...audit,status:"NOT_TOKENIZED"}))),"tokenize");
 assert.equal(eligibleAction(snap(app,loaded({...token,status:"PENDING"}),loaded({...audit,status:"PENDING"}))),"tokenize");
 assert.equal(eligibleAction(snap(app,error,loaded({...audit,status:"NOT_TOKENIZED"}))),null);
 assert.equal(eligibleAction(snap(app,missing,error)),null);
 assert.equal(eligibleAction(snap(app,missing,loaded(audit))),null);
});
test("mismatch, unavailable or incomplete checks, differing transaction or application block funding",()=>{
 for(const a of [{...audit,status:"MISMATCH"},{...audit,status:"UNAVAILABLE"},{...audit,checks:{}},{...audit,checks:{...checks,principalMatches:false}},{...audit,transactionHash:"other"},{...audit,applicationId:"other"}])assert.equal(eligibleAction(snap(app,loaded(token),loaded(a))),null);
 assert.equal(eligibleAction(snap(app,loaded(token),error)),null);
});
test("closure only for simulated funded approved loan; no action after closure",()=>{
 let funded={...app,lifecycleStatus:"FUNDED",fundingMode:"SIMULATED",fundedAt:"2026-01-01",fundedAmount:280000};
 assert.equal(eligibleAction(snap(funded)),"close");
 assert.equal(eligibleAction(snap({...funded,closedAt:"2026-01-01"})),null);
 assert.equal(eligibleAction(snap({...funded,fundingMode:null})),null);
 assert.equal(eligibleAction(snap({...funded,lifecycleStatus:"CLOSED"})),null);
});
test("preflight rejects changed evidence and stale application",()=>{
 assert.equal(sameActionEvidence(snap(),snap(),"fund"),true);
 assert.equal(sameActionEvidence(snap(),snap({...app,updatedAt:"later"}),"fund"),false);
 assert.equal(sameActionEvidence(snap(),snap(app,loaded({...token,transactionHash:"changed"}),loaded({...audit,transactionHash:"changed"})),"fund"),false);
});
test("response parsing rejects incorrect record and incomplete completed token",()=>{
 assert.throws(()=>parseToken({...token,applicationId:"wrong"},"test-a"));
 assert.throws(()=>parseToken({...token,transactionHash:null},"test-a"));
 assert.throws(()=>parseAudit({...audit,checks:{foo:"true"}},"test-a"));
 assert.throws(()=>parseAudit({...audit,applicationId:"wrong"},"test-a"));
 assert.equal(parseToken(token,"test-a").tokenId,1);
});
test("mutation responses must confirm the expected state and ID",()=>{
 assert.doesNotThrow(()=>validateActionResult("tokenize",token,"test-a"));
 assert.throws(()=>validateActionResult("tokenize",{...token,status:"PENDING"},"test-a"));
 assert.doesNotThrow(()=>validateActionResult("fund",{applicationId:"test-a",lifecycleStatus:"FUNDED",fundedAmount:280000,fundingMode:"SIMULATED",fundedAt:"now",fundedBy:"staff"},"test-a"));
 assert.throws(()=>validateActionResult("fund",{applicationId:"wrong",lifecycleStatus:"FUNDED"},"test-a"));
 assert.doesNotThrow(()=>validateActionResult("close",{applicationId:"test-a",lifecycleStatus:"CLOSED",closureReason:"SIMULATED_SETTLEMENT",closedAt:"now",closedBy:"staff"},"test-a"));
 assert.throws(()=>validateActionResult("close",{applicationId:"test-a",lifecycleStatus:"CLOSED"},"test-a"));
});
