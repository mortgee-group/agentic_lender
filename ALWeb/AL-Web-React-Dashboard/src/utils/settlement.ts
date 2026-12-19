import type {CoreApplication} from "../services/api";

export type SettlementApplication = CoreApplication & {
 fundedAmount?: number|null; fundedAt?: string|null; fundedBy?: string|null; fundingMode?: string|null;
 closedAt?: string|null; closedBy?: string|null; closureReason?: string|null;
};
export type Tokenization = {
 applicationId:string; status:"PENDING"|"COMPLETED"; tokenId?:number|null; chainId?:number|null;
 transactionHash?:string|null; contractAddress?:string|null; auditHash?:string|null;
 createdAt?:string|null; completedAt?:string|null;
};
export type AuditVerification = {
 applicationId:string; status:"VERIFIED"|"MISMATCH"|"NOT_TOKENIZED"|"PENDING"|"UNAVAILABLE";
 tokenId?:number|null; chainId?:number|null; contractAddress?:string|null; transactionHash?:string|null;
 transactionBlockNumber?:number|null; verificationBlockNumber?:number|null;
 recomputedAuditHash?:string|null; storedAuditHash?:string|null; onChainAuditHash?:string|null; eventAuditHash?:string|null;
 checks:Record<string,boolean|null>; detail?:string|null; verifiedAt:string;
};
export type Evidence<T> = {state:"loaded";value:T}|{state:"missing"|"error";message:string};
export type SettlementSnapshot = {application:SettlementApplication;token:Evidence<Tokenization>;audit:Evidence<AuditVerification>};
export type SettlementAction = "tokenize"|"fund"|"close";
const object=(value:unknown):value is Record<string,unknown>=>Boolean(value)&&typeof value==="object"&&!Array.isArray(value);
const nonempty=(value:unknown):value is string=>typeof value==="string"&&value.trim().length>0;
const positive=(value:unknown):value is number=>typeof value==="number"&&Number.isFinite(value)&&value>0;
const integer=(value:unknown,min:number):value is number=>typeof value==="number"&&Number.isSafeInteger(value)&&value>=min;
const equalText=(a:unknown,b:unknown)=>nonempty(a)&&nonempty(b)&&a.toLowerCase().replace(/^0x/,"")===b.toLowerCase().replace(/^0x/,"");
export function parseToken(value:unknown,id:string):Tokenization {
 if(!object(value)||value.applicationId!==id||!["PENDING","COMPLETED"].includes(String(value.status)))throw new Error("Unrecognised or mismatched tokenization response.");
 if(value.status==="COMPLETED"&&(!integer(value.tokenId,0)||!integer(value.chainId,1)||!nonempty(value.transactionHash)||!nonempty(value.contractAddress)||!nonempty(value.auditHash)))throw new Error("Completed tokenization metadata is incomplete.");
 return value as Tokenization;
}
export function parseAudit(value:unknown,id:string):AuditVerification {
 if(!object(value)||value.applicationId!==id||!["VERIFIED","MISMATCH","NOT_TOKENIZED","PENDING","UNAVAILABLE"].includes(String(value.status))||!object(value.checks)||!nonempty(value.verifiedAt)||!Object.values(value.checks).every(v=>v===null||typeof v==="boolean"))throw new Error("Unrecognised or mismatched audit response.");
 return value as AuditVerification;
}
const expectedChecks=["recomputedHashMatchesStored","recomputedHashMatchesOnChain","storedHashMatchesOnChain","chainIdMatches","contractAddressMatches","applicationTokenMatches","transactionReceiptMatches","eventAuditHashMatches","principalMatches","aprMatches","termMatches","borrowerIdentifierMatches"];
export function verifiedToken(token:Tokenization,audit:AuditVerification):boolean {
 return token.applicationId===audit.applicationId&&token.status==="COMPLETED"&&audit.status==="VERIFIED"&&
 integer(token.tokenId,1)&&token.tokenId===audit.tokenId&&token.chainId===audit.chainId&&equalText(token.transactionHash,audit.transactionHash)&&
 equalText(token.contractAddress,audit.contractAddress)&&equalText(token.auditHash,audit.storedAuditHash)&&
 equalText(token.auditHash,audit.onChainAuditHash)&&equalText(token.auditHash,audit.recomputedAuditHash)&&
 equalText(token.auditHash,audit.eventAuditHash)&&expectedChecks.every(key=>audit.checks[key]===true)&&Object.values(audit.checks).every(v=>v===true);
}
/** UI is deliberately conservative; AL-Core remains authoritative. Never treat a failed GET as a missing record. */
export function eligibleAction(snapshot:SettlementSnapshot):SettlementAction|null {
 const {application:a,token,audit}=snapshot;
 if(a.underwriterDecision!=="APPROVED")return null;
 if(a.lifecycleStatus==="FUNDED"&&a.fundingMode==="SIMULATED"&&nonempty(a.fundedAt)&&a.closedAt==null)return "close";
 if(a.lifecycleStatus!=="UNDERWRITER_APPROVED"||[a.fundedAt,a.fundedAmount,a.fundedBy,a.fundingMode,a.closedAt].some(v=>v!=null)||!positive(a.approvedLoanAmount))return null;
 if(token.state==="missing"&&audit.state==="loaded"&&audit.value.status==="NOT_TOKENIZED")return "tokenize";
 if(token.state==="loaded"&&token.value.applicationId===a.applicationId){
  // Backend recovery of PENDING looks for the original transaction and never blindly re-mints.
  if(token.value.status==="PENDING"&&audit.state==="loaded"&&audit.value.status==="PENDING")return "tokenize";
  if(token.value.status==="COMPLETED"&&audit.state==="loaded"&&verifiedToken(token.value,audit.value))return "fund";
 }
 return null;
}
export function sameActionEvidence(before:SettlementSnapshot,after:SettlementSnapshot,action:SettlementAction):boolean {
 if(before.application.applicationId!==after.application.applicationId||before.application.updatedAt!==after.application.updatedAt||eligibleAction(before)!==action||eligibleAction(after)!==action)return false;
 if(action==="close")return before.application.fundedAt===after.application.fundedAt&&before.application.fundedAmount===after.application.fundedAmount;
 if(before.token.state!==after.token.state||before.application.approvedLoanAmount!==after.application.approvedLoanAmount)return false;
 if(before.token.state==="loaded"&&after.token.state==="loaded"){
  const a=before.token.value,b=after.token.value;
  return a.status===b.status&&a.tokenId===b.tokenId&&a.chainId===b.chainId&&a.transactionHash===b.transactionHash&&a.auditHash===b.auditHash&&a.contractAddress===b.contractAddress;
 }
 return true;
}
export function validateActionResult(action:SettlementAction,value:unknown,id:string):void {
 if(action==="tokenize"){if(parseToken(value,id).status!=="COMPLETED")throw new Error("Minting completion was not confirmed.");return;}
 if(!object(value)||value.applicationId!==id)throw new Error("Unexpected settlement response; refresh before retrying.");
 if(action==="fund"&&(value.lifecycleStatus!=="FUNDED"||value.fundingMode!=="SIMULATED"||!positive(value.fundedAmount)||!nonempty(value.fundedAt)||!nonempty(value.fundedBy)))throw new Error("Funding completion was not confirmed.");
 if(action==="close"&&(value.lifecycleStatus!=="CLOSED"||value.closureReason!=="SIMULATED_SETTLEMENT"||!nonempty(value.closedAt)||!nonempty(value.closedBy)))throw new Error("Closure completion was not confirmed.");
}
