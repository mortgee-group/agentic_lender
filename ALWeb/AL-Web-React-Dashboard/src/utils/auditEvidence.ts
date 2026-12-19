import type {CoreApplication,UnderwritingResponse} from "../services/api";

/** Never associate evidence with a different application or infer a decision. */
export function isMatchingAuditEvidence(value:unknown, applicationId:string):value is UnderwritingResponse {
 if(!value||typeof value!=="object")return false;
 const record=value as Record<string,unknown>;
 return record.applicationId===applicationId&&typeof record.decision==="string"&&record.decision.trim().length>0;
}

/** Prefer a deliberated record for the initial selection; never substitute for an explicit ID. */
export function selectAuditApplication(records:CoreApplication[],selectedId:string|null):CoreApplication|null {
 if(selectedId!==null)return records.find(record=>record.applicationId===selectedId)??null;
 return records.find(record=>record.lifecycleStatus!=="APPLIED")??records[0]??null;
}

/** Display voting/consensus detail only if explicitly supplied, not inferred from recommendation. */
export function explicitAuditConsensus(value:unknown):unknown {
 if(!value||typeof value!=="object")return null;
 const record=value as Record<string,unknown>;
 return record.agent_consensus??record.agentConsensus??record.consensus??null;
}
