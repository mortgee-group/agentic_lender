import {useEffect,useState} from "react";
import AiResults from "../components/AiResults";
import {ApiError,getCoreApplications,getSavedCoreUnderwriting,type CoreApplication,type UnderwritingResponse} from "../services/api";
import {explicitAuditConsensus,isMatchingAuditEvidence,selectAuditApplication} from "../utils/auditEvidence";

type Props={selectedId:string|null;onSelect:(id:string)=>void;onViewFile:(id:string)=>void};
type EvidenceState={id:string;refresh:number;status:"loading"|"loaded"|"missing"|"error";decision?:UnderwritingResponse;message?:string};
const euro=new Intl.NumberFormat("en-IE",{style:"currency",currency:"EUR",maximumFractionDigits:0});
const money=(v:number|null|undefined)=>typeof v==="number"&&Number.isFinite(v)?euro.format(v):"Not available";
const percent=(v:number|null|undefined)=>typeof v==="number"&&Number.isFinite(v)?v.toFixed(1)+"%":"Not assessed";
const readable=(v:unknown)=>typeof v==="string"?v:JSON.stringify(v,null,2);

/** Read-only Underwriter audit console; AL-Core verifies Firebase identity and role. */
export default function AIAuditConsole({selectedId,onSelect,onViewFile}:Props){
 const [applications,setApplications]=useState<CoreApplication[]>([]);
 const [listStatus,setListStatus]=useState<"loading"|"loaded"|"error">("loading");
 const [listError,setListError]=useState("");
 const [refresh,setRefresh]=useState(0);
 const [evidence,setEvidence]=useState<EvidenceState|null>(null);

 useEffect(()=>{
  let active=true;
  setListStatus("loading");setListError("");setApplications([]);setEvidence(null);
  getCoreApplications().then(records=>{
   if(!active)return;
   setApplications(records);setListStatus("loaded");
  }).catch((error:unknown)=>{
   if(!active)return;
   setListStatus("error");
   setListError(error instanceof Error?error.message:"Unable to retrieve authorised applications.");
  });
  return()=>{active=false;};
 },[refresh]);

 const selected=listStatus==="loaded"?selectAuditApplication(applications,selectedId):null;
 const id=selected?.applicationId;
 const lifecycle=selected?.lifecycleStatus;
 useEffect(()=>{
  if(!id||lifecycle==="APPLIED"){setEvidence(null);return;}
  let active=true;
  setEvidence({id,refresh,status:"loading"});
  getSavedCoreUnderwriting(id).then(result=>{
   if(!active)return;
   if(!isMatchingAuditEvidence(result,id)){
    setEvidence({id,refresh,status:"error",message:"AL-Core returned incomplete or mismatched AI evidence."});
    return;
   }
   setEvidence({id,refresh,status:"loaded",decision:result});
  }).catch((error:unknown)=>{
   if(!active)return;
   const missing=error instanceof ApiError&&error.status===404;
   setEvidence({id,refresh,status:missing?"missing":"error",message:missing
    ?"No saved AI underwriting decision was found for this application."
    :error instanceof ApiError&&error.status===403?"AL-Core denied access to the saved evidence (HTTP 403)."
    :error instanceof Error?error.message:"Unable to retrieve saved AI evidence."});
  });
  return()=>{active=false;};
 },[id,lifecycle,refresh]);

 const current=evidence?.id===id&&evidence?.refresh===refresh?evidence:null;
 const decision=current?.status==="loaded"?current.decision??null:null;
 const consensus=explicitAuditConsensus(decision);
 return <section className="page active">
  <div className="flex-between"><div><span className="eyebrow">Underwriter portfolio · AL-Core</span>
   <h1 className="page-title">AI Audit & Deliberation</h1>
   <p className="subtitle">Review saved committee findings, recommendations and lending evidence.</p>
  </div><button className="btn secondary" type="button" onClick={()=>{setEvidence(null);setListStatus("loading");setRefresh(n=>n+1);}} disabled={listStatus==="loading"}>Refresh</button></div>
  <div className="notice"><strong>Read-only audit.</strong> Evidence is retrieved from Firestore through AL-Core. No AI inference or lending decision is triggered here.</div>
  {listStatus==="loading"&&<div className="panel pad" role="status">Loading authorised applications…</div>}
  {listStatus==="error"&&<div className="panel pad auth-error" role="alert">{listError}</div>}
  {listStatus==="loaded"&&<>
   <div className="panel pad audit-selector">
    <div className="field"><label htmlFor="audit-application">Application</label>
     <select id="audit-application" value={id??""} onChange={event=>onSelect(event.target.value)} disabled={!applications.length}>
      {!id&&<option value="">Select an application</option>}
      {applications.map(application=><option key={application.applicationId} value={application.applicationId}>{application.applicationId} — {application.property?.county??"Unknown county"} ({application.lifecycleStatus})</option>)}
     </select>
    </div>
    {selected&&<button className="btn secondary" type="button" onClick={()=>onViewFile(selected.applicationId)}>View live loan file →</button>}
   </div>
   {!applications.length&&<div className="panel pad section"><h2>No accessible applications</h2><p>No application records were returned by AL-Core.</p></div>}
   {applications.length>0&&!selected&&<div className="panel pad section" role="status">The selected application is not available. Select another authorised application.</div>}
   {selected&&<>
    <div className="grid3 portal-metrics">
     <div className="panel stat"><div className="label">Application lifecycle</div><div className="value audit-value">{selected.lifecycleStatus}</div><div className="mini">Current stored status</div></div>
     <div className="panel stat"><div className="label">Requested mortgage</div><div className="value audit-value">{money(selected.requestedLoanAmount)}</div><div className="mini">Application record</div></div>
     <div className="panel stat"><div className="label">Estimated LTV</div><div className="value audit-value">{percent(selected.estimatedLTV)}</div><div className="mini">{selected.riskTier??"Not assessed"}</div></div>
    </div>
    <div className="panel pad section">
     <h2>Human underwriting decision</h2>
     <p><strong>{selected.underwriterDecision??"No human decision recorded"}</strong></p>
     {selected.decidedBy&&<p>Deciding officer: {selected.decidedBy}</p>}
     {selected.decidedAt&&<p>Recorded: {selected.decidedAt}</p>}
     <p className="core-note">This is the stored human decision, separate from the AI recommendation below.</p>
    </div>
    {lifecycle==="APPLIED"?<div className="panel pad section"><h2>Awaiting AI deliberation</h2><p>AI underwriting has not completed for this application. Open its live loan file to run the authorised workflow.</p></div>:<>
     {(!current||current.status==="loading")&&<div className="panel pad section" role="status">Retrieving saved AI underwriting evidence…</div>}
     {(current?.status==="missing"||current?.status==="error")&&<div className="panel pad section" role={current.status==="error"?"alert":"status"}><h2>{current.status==="missing"?"No saved evidence":"Unable to load evidence"}</h2><p>{current.message}</p><p className="core-note">No example data is substituted. Refresh to retry.</p></div>}
     {decision&&<>
      <div className="panel pad section"><h2>Committee outcome & consensus</h2>
       <p><strong>{decision.decision}</strong> — AI recommendation, not human sign-off.</p>
       {consensus!=null?<pre className="ai-raw-trail">{readable(consensus)}</pre>:<p className="core-note">No separate consensus or voting record was supplied. Review the saved individual agent outputs and decision trail below.</p>}
      </div>
      <AiResults assessment={null} decision={decision} saved/>
     </>}
    </>}
   </>}
  </>}
 </section>;
}
