import type {CoreApplication} from "../services/api";
import {evidenceLabel,field,noEvidence,type ReportEvidence} from "./reportEvidence.ts";

/** All values originate from authenticated read endpoints; no action is performed by export. */
type ExportApplication=CoreApplication&{
 DTI?:number|null;fundedAmount?:number|null;fundedAt?:string|null;fundedBy?:string|null;
 fundingMode?:string|null;closedAt?:string|null;closedBy?:string|null;closureReason?:string|null;
};
type ReportRow=[section:string,label:string,value:string];
const empty=(v:unknown)=>v===null||v===undefined||v===""||!Number.isFinite(typeof v==="number"?v:0)?"Not available":typeof v==="object"?(JSON.stringify(v,null,2)??"Not available"):String(v);
const money=(v:unknown)=>typeof v==="number"&&Number.isFinite(v)?"EUR "+new Intl.NumberFormat("en-IE",{minimumFractionDigits:2,maximumFractionDigits:2}).format(v):"Not available";
const percent=(v:unknown)=>typeof v==="number"&&Number.isFinite(v)?v.toFixed(2)+"%":"Not available";
const date=(v:unknown)=>typeof v==="string"&&Number.isFinite(Date.parse(v))?new Date(v).toISOString():"Not available";
const decision=(a:ExportApplication)=>a.underwriterDecision??"Not recorded (not an approval)";
const safelyQuotedCsvCell=(v:unknown):string=>{
 const raw=v==null?"":String(v);
 // Prevent interpretation of untrusted text as a spreadsheet formula.
 const safe=typeof v!=="number"&&(/^[\s\uFEFF]*[=+@\-]/.test(raw)||/^[\t\r\n]/.test(raw))?`'${raw}`:raw;
 return '"'+safe.replace(/"/g,'""')+'"';
};
const csv=(rows:unknown[][])=>"\uFEFF"+rows.map(row=>row.map(safelyQuotedCsvCell).join(",")).join("\r\n")+"\r\n";
const valuation=(e:ReportEvidence):unknown=>{
 const outputs=field(e.ai,"agent_outputs");
 if(!outputs||typeof outputs!=="object"||Array.isArray(outputs))return undefined;
 const record=(outputs as Record<string,unknown>).valuation;
 return record&&typeof record==="object"&&!Array.isArray(record)?(record as Record<string,unknown>).predicted_value:undefined;
};
const auditStatus=(e:ReportEvidence)=>field(e.audit,"status")??(e.audit.status==="available"?"Not provided":evidenceLabel(e.audit));
export function makePortfolioCsv(applications:CoreApplication[],evidenceById:ReadonlyMap<string,ReportEvidence>=new Map()):string{
 const header=["Application ID","Lifecycle status","Human decision","Decided by UID","Decision timestamp",
  "Borrower UID","Broker UID","County","Property type","Asking price EUR","Deposit EUR",
  "Requested loan EUR","Mortgage term years","Gross annual income EUR","Existing liabilities EUR",
  "Estimated LTV percent","Stored DTI percent","Risk tier","Approval likelihood","Submitted at",
  "AI evidence retrieval","AI recommendation","AI underwriting valuation EUR","Tokenization retrieval","Tokenization status",
  "Token ID","Transaction hash","Contract address","Chain ID","Stored audit hash",
  "Audit verification retrieval","Audit verification status","Verified at","Recomputed audit hash","On-chain audit hash",
  "Approved principal EUR","Approved APR basis points","Funded amount EUR","Funded at","Funding mode","Closed at","Closure reason"];
 const rows=applications.map(original=>{
  const a=original as ExportApplication;
  const e=evidenceById.get(a.applicationId)??noEvidence;
  return [a.applicationId,a.lifecycleStatus,a.underwriterDecision??"",a.decidedBy??"",a.decidedAt??"",
   a.borrowerId,a.brokerId??"",a.property?.county??"",a.property?.property_type??"",
   a.sellerAskingPrice,a.deposit,a.requestedLoanAmount??"",a.requestedMortgageTerm,
   a.householdAnnualGrossIncome,a.existingDebtLiabilities,a.estimatedLTV??"",a.DTI??"",
   a.riskTier??"",a.approvalLikelihood??"",a.submittedAt??"",
   evidenceLabel(e.ai),field(e.ai,"decision")??"",valuation(e)??"",evidenceLabel(e.tokenization),field(e.tokenization,"status")??"",
   field(e.tokenization,"tokenId")??"",field(e.tokenization,"transactionHash")??"",field(e.tokenization,"contractAddress")??"",field(e.tokenization,"chainId")??"",field(e.tokenization,"auditHash")??"",
   evidenceLabel(e.audit),auditStatus(e),field(e.audit,"verifiedAt")??"",field(e.audit,"recomputedAuditHash")??"",field(e.audit,"onChainAuditHash")??"",
   a.approvedLoanAmount??"",a.approvedAprBasisPoints??"",a.fundedAmount??"",a.fundedAt??"",a.fundingMode??"",a.closedAt??"",a.closureReason??""];
 });
 return csv([header,...rows]);
}

export function reportRows(original:CoreApplication,e:ReportEvidence=noEvidence):ReportRow[]{
 const a=original as ExportApplication;
 const rows:ReportRow[]=[];
 const add=(section:string,label:string,value:unknown)=>rows.push([section,label,empty(value)]);
 const group=(section:string,entries:[string,unknown][])=>entries.forEach(([label,value])=>add(section,label,value));
 group("APPLICATION",[
  ["Application ID",a.applicationId],["Lifecycle status",a.lifecycleStatus],["Submitted",date(a.submittedAt)],
  ["Last updated",date(a.updatedAt)],["Borrower UID",a.borrowerId],["Assigned broker UID",a.brokerId],
 ]);
 group("FINANCIAL DETAILS",[
  ["Property asking price",money(a.sellerAskingPrice)],["Deposit",money(a.deposit)],["Requested mortgage",money(a.requestedLoanAmount)],
  ["Mortgage term (years)",a.requestedMortgageTerm],["Gross household annual income",money(a.householdAnnualGrossIncome)],
  ["Existing debt liabilities",money(a.existingDebtLiabilities)],["Estimated LTV",percent(a.estimatedLTV)],["Stored DTI",percent(a.DTI)],
 ]);
 group("PROPERTY",[
  ["County",a.property?.county],["Property type",a.property?.property_type],["Floor area (sqm)",a.property?.floor_area],
  ["Bedrooms",a.property?.bedrooms],["Bathrooms",a.property?.bathrooms],["Year built",a.property?.year_built],["BER",a.property?.ber_rating],
 ]);
 group("PERSISTED AI UNDERWRITING",[
  ["Evidence retrieval",evidenceLabel(e.ai)],["Retrieval detail",e.ai.detail],["AI recommendation (not human approval)",field(e.ai,"decision")],
  ["Application risk tier",a.riskTier],["Application approval likelihood",a.approvalLikelihood],
  ["AI underwriting valuation",money(valuation(e))],["AI DTI",percent(field(e.ai,"DTI"))],
  ["AI LTV",percent(field(e.ai,"estimatedLTV"))],["Decision rationale",field(e.ai,"rationale")],
  ["Conditions",field(e.ai,"conditions")],["Credit memorandum",field(e.ai,"credit_memo")],
  ["Agent outputs",field(e.ai,"agent_outputs")],["Saved deliberation trail",field(e.ai,"agent_trails")],
  ["Separate consensus record",field(e.ai,"agent_consensus")??field(e.ai,"agentConsensus")??field(e.ai,"consensus")],
 ]);
 group("FINAL HUMAN UNDERWRITER DECISION",[
  ["Decision",decision(a)],["Deciding officer UID",a.decidedBy],["Decision time",date(a.decidedAt)],
  ["Approved principal",money(a.approvedLoanAmount)],["Approved APR (basis points)",a.approvedAprBasisPoints],
  ["Interest rate confirmed",a.interestRateConfirmed],
 ]);
 group("FUNDING AND CLOSURE",[
  ["Funding mode",a.fundingMode],["Funded amount",money(a.fundedAmount)],["Funded at",date(a.fundedAt)],
  ["Funded by",a.fundedBy],["Closed at",date(a.closedAt)],["Closed by",a.closedBy],["Closure reason",a.closureReason],
 ]);
 group("TOKENIZATION",[
  ["Evidence retrieval",evidenceLabel(e.tokenization)],["Retrieval detail",e.tokenization.detail],
  ...["status","tokenId","transactionHash","contractAddress","chainId","auditHash","createdAt","completedAt"].map(key=>[key,field(e.tokenization,key)] as [string,unknown]),
 ]);
 group("BLOCKCHAIN AUDIT VERIFICATION",[
  ["Evidence retrieval",evidenceLabel(e.audit)],["Retrieval detail",e.audit.detail],["Backend verification status",auditStatus(e)],
  ...["verifiedAt","detail","tokenId","transactionHash","contractAddress","chainId","transactionBlockNumber","verificationBlockNumber","recomputedAuditHash","storedAuditHash","onChainAuditHash","eventAuditHash"].map(key=>[key,field(e.audit,key)] as [string,unknown]),
 ]);
 const checks=field(e.audit,"checks");
 if(checks&&typeof checks==="object"&&!Array.isArray(checks)){
  for(const [key,value] of Object.entries(checks)){
   add("BLOCKCHAIN AUDIT VERIFICATION",key,value===true?"PASS":value===false?"FAIL":"Not performed");
  }
 }
 group("LIMITATIONS",[
  ["Scope","Read-only evidence export from authorised AL-Core responses. Not an executed loan agreement."],
  ["Verification","Backend audit status is a point-in-time result; this report is not independently signed or verified."],
  ["Lending","CLOSED does not imply approval. No AI inference, funding, signing, settlement or blockchain transaction was performed by this export."],
  ["Missing evidence","Unavailable data is not invented. AI underwriting valuation may differ from separately saved collateral assessment evidence."],
 ]);
 return rows;
}

export function makeAuditCsv(record:CoreApplication,evidence:ReportEvidence=noEvidence):string{
 // Split oversized values into continuation rows rather than exceed common spreadsheet cell limits.
 const rows=reportRows(record,evidence).flatMap(([section,label,value])=>{
  const parts=value.match(/[\s\S]{1,16000}/g)??[""];
  return parts.map((part,index)=>[section,index===0?label:label+" (continued "+(index+1)+")",part]);
 });
 return csv([["Section","Field","Value"],...rows]);
}
export function reportLines(record:CoreApplication,evidence:ReportEvidence=noEvidence):string[]{
 const lines=["AGENTIC LENDER - MORTGAGE APPLICATION REPORT","Read-only audit export. Generated: "+new Date().toISOString(),
  "Sources: authenticated AL-Core application, saved AI decision, tokenization and audit verification."];
 let section="";
 for(const [group,label,value] of reportRows(record,evidence)){
  if(group!==section){lines.push("",group);section=group;}
  lines.push(label+": "+value);
 }
 return lines;
}
// Portable dependency-free PDF writer (PDF 1.4, standard Helvetica).
// It intentionally supports plain ASCII PDF text. Non-ASCII is transliterated or replaced.
const ascii=(s:string)=>s.replace(/€/g,"EUR ").replace(/[‘’]/g,"\x27").replace(/[“”]/g,"\x22").replace(/[–—]/g,"-").normalize("NFKD").replace(/[\u0300-\u036f]/g,"").replace(/[^\x20-\x7E]/g,"?");
const pdfEscape=(s:string)=>ascii(s).replace(/\\/g,"\\\\").replace(/\(/g,"\\(").replace(/\)/g,"\\)");
function wrapText(s:string,max=55):string[]{
 if(s.length<=max)return [s];
 const result:string[]=[];let chunk=s;
 while(chunk.length>max){
  let at=chunk.lastIndexOf(" ",max);
  if(at<1)at=max;
  result.push(chunk.slice(0,at));
  chunk=chunk.slice(at).trimStart();
 }
 result.push(chunk);
 return result;
}
/** Reserve room for branding on page 1; other pages use standard body spacing. */
function splitPdfPages(lines:string[],firstPageLimit=46,otherPageLimit=51):string[][]{
 const pages:string[][]=[lines.slice(0,firstPageLimit)];
 for(let i=firstPageLimit;i<lines.length;i+=otherPageLimit)pages.push(lines.slice(i,i+otherPageLimit));
 return pages;
}

/** Dependency-free vector AL logo on the first page.
 * This is a typographic mark, not an embedded official image asset.
 */
function firstPageLogoCommands():string[]{
 return [
  "0.08 0.29 0.55 rg 45 782 34 34 re f",
  "1 1 1 rg BT /F2 16 Tf 52 794 Td (AL) Tj ET",
  "0.09 0.18 0.35 rg BT /F2 18 Tf 90 800 Td (Agentic Lender) Tj ET",
  "0.35 0.35 0.35 rg BT /F1 9 Tf 90 786 Td (Mortgage Application Report) Tj ET",
  "0.82 0.86 0.92 RG 45 773 m 550 773 l S",
  "0 0 0 rg",
 ];
}

export function makeReportPdf(record:CoreApplication,evidence:ReportEvidence=noEvidence):Uint8Array{
 // Header contains the report title; avoid printing it twice on page one.
 const lines=reportLines(record,evidence).slice(1).flatMap(line=>line.split(/\r?\n/).flatMap(part=>wrapText(ascii(part))));
 const groups=splitPdfPages(lines);
 const objects:string[]=[
  "<< /Type /Catalog /Pages 2 0 R >>",
  "",
  "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
  "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold >>",
 ];
 const pageIds:number[]=[];
 for(let page=0;page<groups.length;page++){
  const commands:string[]=[];
  if(page===0)commands.push(...firstPageLogoCommands());
  const startY=page===0?746:770;
  for(let line=0;line<groups[page].length;line++){
   const label=groups[page][line];
   const bold=["APPLICATION","FINANCIAL DETAILS","PROPERTY","PERSISTED AI UNDERWRITING","FINAL HUMAN UNDERWRITER DECISION","TOKENIZATION","BLOCKCHAIN AUDIT VERIFICATION","FUNDING AND CLOSURE","LIMITATIONS"].includes(label);
   commands.push("BT /"+(bold?"F2":"F1")+" "+(bold?11:9)+" Tf 45 "+(startY-line*14)+" Td ("+pdfEscape(label)+") Tj ET");
  }
  commands.push("BT /F1 8 Tf 45 40 Td (Page "+(page+1)+" of "+groups.length+") Tj ET");
  const stream=commands.join("\n")+"\n";
  const contentId=objects.length+1;
  objects.push("<< /Length "+stream.length+" >>\nstream\n"+stream+"endstream");
  const pageId=objects.length+1;
  objects.push("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Resources << /Font << /F1 3 0 R /F2 4 0 R >> >> /Contents "+contentId+" 0 R >>");
  pageIds.push(pageId);
 }
 objects[1]="<< /Type /Pages /Count "+pageIds.length+" /Kids ["+pageIds.map(id=>id+" 0 R").join(" ")+"] >>";
 let pdf="%PDF-1.4\n";
 const offsets=[0];
 for(let i=0;i<objects.length;i++){
  offsets.push(pdf.length);
  pdf+=(i+1)+" 0 obj\n"+objects[i]+"\nendobj\n";
 }
 const xrefOffset=pdf.length;
 pdf+="xref\n0 "+(objects.length+1)+"\n0000000000 65535 f \n";
 for(let i=1;i<offsets.length;i++)pdf+=String(offsets[i]).padStart(10,"0")+" 00000 n \n";
 pdf+="trailer\n<< /Size "+(objects.length+1)+" /Root 1 0 R >>\nstartxref\n"+xrefOffset+"\n%%EOF\n";
 return new TextEncoder().encode(pdf);
}
export function downloadBrowserFile(data:BlobPart,mime:string,filename:string):void{
 const blob=new Blob([data],{type:mime});
 const url=URL.createObjectURL(blob);
 const anchor=document.createElement("a");anchor.href=url;anchor.download=filename;
 document.body.appendChild(anchor);anchor.click();anchor.remove();
 window.setTimeout(()=>URL.revokeObjectURL(url),60000);
}
export const safeFilename=(id:string)=>id.replace(/[^a-zA-Z0-9_-]/g,"_").slice(0,80);
