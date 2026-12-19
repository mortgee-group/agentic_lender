import {useEffect,useRef,useState} from "react";
import {getCoreApplications,getCoreApplication,type CoreApplication} from "../services/api";
import {getReportEvidence,getPortfolioEvidence} from "../services/reportExports";
import {downloadBrowserFile,makePortfolioCsv,makeReportPdf,makeAuditCsv,safeFilename} from "../utils/exportReports";

/** Underwriter-only navigation. AL-Core enforces the actual permissions on every read. */
export default function DecisionExports(){
 const [applications,setApplications]=useState<CoreApplication[]>([]);
 const [status,setStatus]=useState<"loading"|"loaded"|"error">("loading");
 const [error,setError]=useState("");
 const [actionError,setActionError]=useState("");
 const [selected,setSelected]=useState("");
 const [busy,setBusy]=useState<"portfolio"|"pdf"|"auditCsv"|null>(null);
 const [progress,setProgress]=useState("");
 const [refresh,setRefresh]=useState(0);
 const activeRef=useRef(false);
 useEffect(()=>{activeRef.current=true;return()=>{activeRef.current=false;};},[]);
 useEffect(()=>{
  let active=true;setStatus("loading");setError("");setApplications([]);
  getCoreApplications().then(items=>{
   if(!active)return;
   setApplications(items);setStatus("loaded");
   setSelected(current=>items.some(a=>a.applicationId===current)?current:(items[0]?.applicationId??""));
  }).catch(e=>{
   if(!active)return;
   setStatus("error");setError(e instanceof Error?e.message:"Unable to load applications.");
  });
  return()=>{active=false;};
 },[refresh]);
 const exportCsv=async()=>{
  if(status!=="loaded"||applications.length===0||busy)return;
  setBusy("portfolio");setActionError("");setProgress("Refreshing authorised records…");
  try{
   const fresh=await getCoreApplications();
   if(!activeRef.current)return;
   setProgress(`Retrieving audit evidence: 0/${fresh.length}`);
   const evidence=await getPortfolioEvidence(fresh,count=>{
    if(activeRef.current)setProgress(`Retrieving audit evidence: ${count}/${fresh.length}`);
   },()=>activeRef.current);
   if(!activeRef.current)return;
   downloadBrowserFile(makePortfolioCsv(fresh,evidence),"text/csv;charset=utf-8","agentic-lender-portfolio.csv");
  }catch(e){if(activeRef.current)setActionError(e instanceof Error?e.message:"Could not create CSV.");}
  finally{if(activeRef.current){setBusy(null);setProgress("");}}
 };
 const exportSelected=async(format:"pdf"|"auditCsv")=>{
  if(status!=="loaded"||!selected||busy||!applications.some(a=>a.applicationId===selected))return;
  const id=selected;
  setBusy(format);setActionError("");setProgress("Retrieving saved AI and blockchain audit evidence…");
  try{
   const item=await getCoreApplication(id);
   if(item.applicationId!==id)throw new Error("AL-Core returned a different application.");
   if(!activeRef.current)return;
   const evidence=await getReportEvidence(item);
   if(!activeRef.current)return;
   if(format==="pdf"){
    const bytes=makeReportPdf(item,evidence);
    downloadBrowserFile(new Uint8Array(bytes).buffer,"application/pdf",`agentic-lender-${safeFilename(id)}.pdf`);
   }else{
    downloadBrowserFile(makeAuditCsv(item,evidence),"text/csv;charset=utf-8",`agentic-lender-audit-${safeFilename(id)}.csv`);
   }
  }catch(e){if(activeRef.current)setActionError(e instanceof Error?e.message:"Unable to generate audit report.");}
  finally{if(activeRef.current){setBusy(null);setProgress("");}}
 };
 return <section className="page active decision-export">
  <span className="eyebrow">Underwriter workspace · Authenticated AL-Core data</span>
  <h1 className="page-title">Decision Reports & Exports</h1>
  <p className="subtitle">Export a read-only portfolio CSV or a single application's PDF/CSV audit pack.</p>
  <div className="notice"><strong>Export is not settlement.</strong> Reports retrieve saved AI findings and blockchain audit verification when available; missing or failed evidence is identified. This page cannot approve, sign, fund or mint a loan. Treat downloaded reports as sensitive.</div>
  <section className="panel pad">
   <div className="flex-between"><div><h2>Authorised application data</h2>
    <p className="core-note">Fetched from AL-Core for the signed-in Underwriter. No bundled sample applications are used.</p></div>
    <button type="button" className="btn secondary" onClick={()=>setRefresh(v=>v+1)} disabled={status==="loading"||Boolean(busy)}>Refresh records</button>
   </div>
   {status==="loading"&&<p role="status">Loading applications…</p>}
   {status==="error"&&<p role="alert" className="auth-error">{error}</p>}
   {status==="loaded"&&<p className="core-note" role="status">{applications.length} authorised application(s) available for export.</p>}
  </section>
  <div className="detail-columns section">
   <section className="panel pad"><h2>Portfolio CSV</h2>
    <p>Download a refreshed portfolio snapshot with recorded decisions, AI recommendation, valuation when supplied, tokenization and blockchain verification status.</p>
    <p className="core-note">The portfolio CSV contains audit summaries; use the individual audit CSV for full saved agent outputs and credit memorandum.</p>
    <button className="btn primary" type="button" disabled={status!=="loaded"||applications.length===0||Boolean(busy)} onClick={()=>void exportCsv()}>{busy==="portfolio"?"Preparing CSV…":"Download portfolio CSV"}</button>
   </section>
   <section className="panel pad"><h2>Individual mortgage audit pack</h2>
    <p>Select a mortgage to download an evidence report with financial details, saved AI credit memorandum, agent deliberation, tokenization metadata and blockchain verification checks.</p>
    <div className="field"><label htmlFor="export-application">Mortgage application</label>
     <select id="export-application" disabled={status!=="loaded"||Boolean(busy)||applications.length===0}
      value={selected} onChange={e=>setSelected(e.target.value)}>
      {applications.length===0&&<option value="">No applications available</option>}
      {applications.map(a=><option value={a.applicationId} key={a.applicationId}>{a.applicationId} — {a.property?.county??"Unknown county"} — {a.lifecycleStatus}</option>)}
     </select></div>
    <p className="core-note">Reports state whether an approval or rejection was actually recorded; CLOSED alone does not imply rejection or approval.</p>
    <div className="live-detail-actions">
     <button className="btn primary" type="button" disabled={status!=="loaded"||!selected||Boolean(busy)}
      onClick={()=>void exportSelected("pdf")}>{busy==="pdf"?"Preparing PDF…":"Download audit PDF"}</button>
     <button className="btn secondary" type="button" disabled={status!=="loaded"||!selected||Boolean(busy)}
      onClick={()=>void exportSelected("auditCsv")}>{busy==="auditCsv"?"Preparing CSV…":"Download audit CSV"}</button>
    </div>
   </section>
  </div>
  {progress&&<p className="core-note section" role="status">{progress}</p>}
  {actionError&&<p className="auth-error section" role="alert">{actionError}</p>}
  <div className="panel pad section"><h2>Audit report scope</h2>
   <p>Verification is the status returned by AL-Core at export time, not an independently signed report. The export operations do not submit any blockchain or mortgage lifecycle transactions.</p>
  </div>
 </section>;
}
