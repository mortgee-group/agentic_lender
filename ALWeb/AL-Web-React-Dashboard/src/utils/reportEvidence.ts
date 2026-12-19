/** Read-only evidence capture. A report must never attach another application's data. */
export type EvidenceStatus="available"|"missing"|"denied"|"error"|"not_requested";
export type EvidenceSection={status:EvidenceStatus;data?:Record<string,unknown>;detail?:string};
export type ReportEvidence={ai:EvidenceSection;tokenization:EvidenceSection;audit:EvidenceSection};
export const noEvidence:ReportEvidence={
 ai:{status:"not_requested"},tokenization:{status:"not_requested"},audit:{status:"not_requested"},
};
export async function captureEvidence(applicationId:string,read:()=>Promise<unknown>):Promise<EvidenceSection>{
 try{
  const result=await read();
  if(!result||typeof result!=="object"||Array.isArray(result)||(result as Record<string,unknown>).applicationId!==applicationId)
   return {status:"error",detail:"Invalid or mismatched application evidence"};
  return {status:"available",data:result as Record<string,unknown>};
 }catch(error){
  const status=error&&typeof error==="object"&&"status" in error?error.status:undefined;
  if(status===401)throw new Error("Authentication expired. Sign in again before exporting.");
  if(status===403)return {status:"denied",detail:"AL-Core denied access"};
  if(status===404)return {status:"missing",detail:"No record returned by AL-Core"};
  return {status:"error",detail:"Evidence request failed"};
 }
}
export function evidenceLabel(section:EvidenceSection):string{
 return section.status==="available"?"Retrieved":section.status==="missing"?"Not found":
  section.status==="denied"?"Access denied":section.status==="error"?"Unavailable (request or identity error)":"Not requested";
}
export const field=(section:EvidenceSection,key:string):unknown=>section.status==="available"?section.data?.[key]:undefined;
