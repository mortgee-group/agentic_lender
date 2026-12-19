import {test} from "node:test";
import assert from "node:assert/strict";
import {makeAuditCsv,makePortfolioCsv,makeReportPdf,reportLines} from "../src/utils/exportReports.ts";
import {captureEvidence,noEvidence} from "../src/utils/reportEvidence.ts";
const record={applicationId:"APP-001",lifecycleStatus:"CLOSED",borrowerId:"=HYPERLINK(1)",brokerId:"B1",
 property:{county:"Kildare",property_type:"DETACHED"},sellerAskingPrice:350000,deposit:70000,requestedLoanAmount:280000,
 requestedMortgageTerm:30,householdAnnualGrossIncome:75000,existingDebtLiabilities:10000,estimatedLTV:80,DTI:25,
 underwriterDecision:"APPROVED",approvedLoanAmount:280000,approvedAprBasisPoints:400,fundedAmount:280000,fundingMode:"SIMULATED",
 submittedAt:"2026-12-19T00:00:00Z"};
const evidence={
 ai:{status:"available",data:{applicationId:"APP-001",decision:"APPROVE",credit_memo:"Long memo (evidence)\nSecond line",agent_outputs:{valuation:{predicted_value:330000}},agent_trails:"Agent trail"}},
 tokenization:{status:"available",data:{applicationId:"APP-001",status:"COMPLETED",tokenId:0,transactionHash:"0xabc",auditHash:"0x123"}},
 audit:{status:"available",data:{applicationId:"APP-001",status:"VERIFIED",verifiedAt:"2026-12-19T00:00:00Z",checks:{principalMatches:true,aprMatches:false,termMatches:null}}}
};
test("includes AI, human, funding and audit evidence in individual exports",()=>{
 const csv=makeAuditCsv(record,evidence);
 for(const text of ["Credit memorandum","Long memo","Second line","Agent trail","330,000","SIMULATED","VERIFIED","0xabc","principalMatches","PASS","aprMatches","FAIL","Not performed"])
  assert.ok(csv.includes(text),text);
 assert.ok(csv.includes("'=HYPERLINK(1)"));
 const report=reportLines(record,evidence).join("\n");
 assert.ok(report.includes("tokenId: 0"));
 assert.ok(report.includes("Backend verification status: VERIFIED"));
});
test("portfolio CSV includes aligned audit summary columns and sanitizes formula",()=>{
 const csv=makePortfolioCsv([record],new Map([["APP-001",evidence]]));
 assert.ok(csv.includes('"VERIFIED"'));
 assert.ok(csv.includes('"330000"'));
 assert.ok(csv.includes("'=HYPERLINK(1)"));
 assert.equal(csv.trim().split("\r\n").length,2);
});
test("missing evidence is not fabricated as approval or verification",()=>{
 const lines=reportLines({...record,underwriterDecision:null},noEvidence).join("\n");
 assert.ok(lines.includes("Not recorded (not an approval)"));
 assert.ok(lines.includes("Backend verification status: Not requested"));
 assert.ok(!lines.includes("Backend verification status: VERIFIED"));
});
test("evidence requests reject cross-record results and distinguish errors",async()=>{
 assert.equal((await captureEvidence("A",async()=>({applicationId:"B"}))).status,"error");
 for(const [status,label] of [[404,"missing"],[403,"denied"],[503,"error"]]){
  assert.equal((await captureEvidence("A",async()=>{throw {status};})).status,label);
 }
 await assert.rejects(captureEvidence("A",async()=>{throw {status:401};}));
});
test("multipage PDF has valid xref location and escaped evidence parentheses",()=>{
 const pdf=new TextDecoder().decode(makeReportPdf(record,{...evidence,ai:{...evidence.ai,data:{...evidence.ai.data,credit_memo:"(a very long evidence line)\\ ".repeat(500)}}}));
 assert.ok(pdf.startsWith("%PDF-1.4"));
 assert.ok(pdf.includes("VERIFIED"));
 assert.ok(pdf.includes("\\(a very long evidence line\\)"));
 const ref=Number(pdf.match(/startxref\n(\d+)/)?.[1]);
 assert.equal(pdf.slice(ref,ref+4),"xref");
 assert.ok(Number(pdf.match(/\/Type \/Pages \/Count (\d+)/)?.[1])>2);
});
