import {test} from "node:test";
import assert from "node:assert/strict";
import {isMatchingAuditEvidence,selectAuditApplication,explicitAuditConsensus} from "../src/utils/auditEvidence.ts";

test("rejects mismatched, missing and empty recommendations",()=>{
 assert.equal(isMatchingAuditEvidence({applicationId:"A",decision:"APPROVE"},"A"),true);
 for(const value of [null,{}, {applicationId:"B",decision:"APPROVE"}, {applicationId:"A",decision:" "}])
  assert.equal(isMatchingAuditEvidence(value,"A"),false);
});
test("initial selection prefers deliberated records and honours explicit selection",()=>{
 const pending={applicationId:"A",lifecycleStatus:"APPLIED"};
 const reviewed={applicationId:"B",lifecycleStatus:"AI_DELIBERATED"};
 assert.equal(selectAuditApplication([pending,reviewed],null),reviewed);
 assert.equal(selectAuditApplication([pending,reviewed],"A"),pending);
 assert.equal(selectAuditApplication([pending,reviewed],"C"),null);
 assert.equal(selectAuditApplication([],null),null);
});
test("does not invent consensus from recommendation or agent outputs",()=>{
 assert.equal(explicitAuditConsensus({decision:"APPROVE",agent_outputs:{valuation:{}}}),null);
 assert.deepEqual(explicitAuditConsensus({agent_consensus:{votes:3}}),{votes:3});
});
