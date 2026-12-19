import {coreRequest,type CoreApplication} from "./api";
import {captureEvidence,type ReportEvidence} from "../utils/reportEvidence";

export async function getReportEvidence(application:CoreApplication):Promise<ReportEvidence>{
 const id=application.applicationId;
 const path=`/applications/${encodeURIComponent(id)}`;
 const [ai,tokenization,audit]=await Promise.all([
  application.lifecycleStatus==="APPLIED"?Promise.resolve({status:"not_requested"} as const):
   captureEvidence(id,()=>coreRequest<unknown>(path+"/ai-decision")),
  captureEvidence(id,()=>coreRequest<unknown>(path+"/tokenization")),
  captureEvidence(id,()=>coreRequest<unknown>(path+"/audit/verify")),
 ]);
 return {ai,tokenization,audit};
}

/** Bounded workers: each application issues at most three authorised GETs. */
export async function getPortfolioEvidence(applications:CoreApplication[],onProgress:(completed:number)=>void,isActive:()=>boolean=()=>true){
 const rows=new Map<string,ReportEvidence>();
 let cursor=0,completed=0,stopped=false;
 const worker=async()=>{
  while(!stopped&&isActive()&&cursor<applications.length){
   const item=applications[cursor++];
   try{
    const evidence=await getReportEvidence(item);
    if(stopped||!isActive())return;
    rows.set(item.applicationId,evidence);
    onProgress(++completed);
   }catch(error){stopped=true;throw error;}
  }
 };
 await Promise.all(Array.from({length:Math.min(3,applications.length)},worker));
 return rows;
}
