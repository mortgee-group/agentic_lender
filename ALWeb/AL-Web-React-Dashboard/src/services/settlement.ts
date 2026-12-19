import {ApiError,coreRequest} from "./api";
import {parseToken,parseAudit,validateActionResult,type SettlementApplication,type Evidence,type SettlementSnapshot,type SettlementAction} from "../utils/settlement";
const path=(id:string)=>`/applications/${encodeURIComponent(id)}`;
async function evidence<T>(request:()=>Promise<unknown>,parse:(value:unknown)=>T,missing=false):Promise<Evidence<T>>{
 try{return {state:"loaded",value:parse(await request())};}
 catch(error){
  if(error instanceof ApiError&&(error.status===401||error.status===403))throw error;
  if(missing&&error instanceof ApiError&&error.status===404)return {state:"missing",message:"No saved tokenization record found."};
  return {state:"error",message:error instanceof Error?error.message:"Unable to retrieve blockchain evidence."};
 }
}
export async function loadSettlement(id:string):Promise<SettlementSnapshot>{
 const application=await coreRequest<SettlementApplication>(path(id));
 if(application?.applicationId!==id)throw new Error("AL-Core returned a different application.");
 // Only approved loans have a settlement workflow. Rejected/legacy records cannot initiate actions.
 if(application.underwriterDecision!=="APPROVED")return {application,token:{state:"missing",message:"No approved mortgage."},audit:{state:"missing",message:"No approved mortgage."}};
 const [token,audit]=await Promise.all([
  evidence(()=>coreRequest<unknown>(path(id)+"/tokenization"),v=>parseToken(v,id),true),
  evidence(()=>coreRequest<unknown>(path(id)+"/audit/verify"),v=>parseAudit(v,id)),
 ]);
 return {application,token,audit};
}
/** No automatic retries. AL-Core determines all amounts, identities and timestamps. */
export async function performSettlement(id:string,action:SettlementAction):Promise<void>{
 const value=await coreRequest<unknown>(path(id)+"/"+action,{method:"POST"});
 validateActionResult(action,value,id);
}
