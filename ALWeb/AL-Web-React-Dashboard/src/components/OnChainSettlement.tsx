import {useEffect,useRef,useState} from "react";
import {ApiError,type CoreApplication} from "../services/api";
import {loadSettlement,performSettlement} from "../services/settlement";
import {eligibleAction,sameActionEvidence,verifiedToken,type SettlementSnapshot,type SettlementAction} from "../utils/settlement";

const money=new Intl.NumberFormat("en-IE",{style:"currency",currency:"EUR"});
const value=(v:unknown)=>v==null?"Not available":String(v);
const time=(v:string|null|undefined)=>v&&!Number.isNaN(Date.parse(v))?new Date(v).toLocaleString("en-IE"):"Not available";
const field=(label:string,v:unknown)=><div className="detail-row" key={label}><span>{label}</span><strong style={{overflowWrap:"anywhere"}}>{value(v)}</strong></div>;
const describe=(e:unknown)=>e instanceof Error?e.message:"Unknown error";
const label=(action:SettlementAction,pending:boolean)=>action==="tokenize"?(pending?"Recover pending tokenization":"Retry tokenization"):action==="fund"?"Simulate loan funding":"Close funded mortgage";

export default function OnChainSettlement({application,ready,onUpdated}:{application:CoreApplication;ready:boolean;onUpdated:()=>void}){
 const [snapshot,setSnapshot]=useState<SettlementSnapshot|null>(null);
 const [loading,setLoading]=useState(true);
 const [busy,setBusy]=useState(false);
 const [confirmed,setConfirmed]=useState(false);
 const [error,setError]=useState("");
 const [message,setMessage]=useState("");
 const [refresh,setRefresh]=useState(0);
 const mounted=useRef(false);
 const lock=useRef(false);
 const id=application.applicationId;
 const approved=application.underwriterDecision==="APPROVED";
 useEffect(()=>{mounted.current=true;return()=>{mounted.current=false;};},[]);
 useEffect(()=>{
  let active=true;setConfirmed(false);setSnapshot(null);setError("");setLoading(true);
  if(!approved){setLoading(false);return;}
  loadSettlement(id).then(result=>{if(active){setSnapshot(result);setLoading(false);}}).catch(e=>{if(active){setError(describe(e));setLoading(false);}});
  return()=>{active=false;};
 },[id,approved,application.updatedAt,application.lifecycleStatus,refresh]);
 if(!approved)return <section className="panel pad section"><h2>On-chain settlement</h2><p className="core-note">Settlement becomes available only after a recorded human approval. Rejected applications cannot be settled.</p></section>;
 const current=snapshot?.application;
 const synced=Boolean(current&&current.applicationId===id&&current.updatedAt===application.updatedAt&&current.lifecycleStatus===application.lifecycleStatus);
 const action=snapshot&&synced?eligibleAction(snapshot):null;
 const token=snapshot?.token.state==="loaded"?snapshot.token.value:null;
 const audit=snapshot?.audit.state==="loaded"?snapshot.audit.value:null;
 const run=async()=>{
  if(!snapshot||!action||!confirmed||!ready||loading||!synced||lock.current)return;
  lock.current=true;setBusy(true);setConfirmed(false);setMessage("");setError("");
  try{
   // Re-read before any write, even if the UI previously had valid evidence.
   const latest=await loadSettlement(id);
   if(!mounted.current)return;
   if(!sameActionEvidence(snapshot,latest,action)){
    setMessage("The application or settlement evidence changed. Review the refreshed record before confirming again.");
    return;
   }
   await performSettlement(id,action);
   if(mounted.current)setMessage("AL-Core confirmed the operation. Refreshing the saved application and blockchain evidence.");
  }catch(e){
   if(mounted.current)setMessage(e instanceof ApiError&&e.status===409?`AL-Core rejected the transition (409): ${e.detail}. Review the refreshed record.`:`Operation not confirmed: ${describe(e)}. Check the refreshed record before trying again; no automatic retry was made.`);
  }finally{
   lock.current=false;
   if(mounted.current){setBusy(false);setSnapshot(null);setLoading(true);setRefresh(n=>n+1);onUpdated();}
  }
 };
 return <section className="panel pad section" aria-label="On-chain settlement">
  <div className="flex-between"><div><h2>On-chain settlement</h2><p className="core-note">Authenticated underwriter workflow. Approval triggers automatic minting; funding and closure are separate simulated operations.</p></div>
   <button type="button" className="btn secondary" disabled={busy||loading||!ready} onClick={()=>{setMessage("");setRefresh(n=>n+1);onUpdated();}}>Refresh settlement</button>
  </div>
  {loading&&<p role="status">Reading saved settlement and blockchain evidence…</p>}
  {error&&<p className="auth-error" role="alert">{error}</p>}
  {message&&<p className="notice" role="status">{message}</p>}
  {snapshot&&current&&<>
   {!synced&&<p className="notice">The application has changed. Refresh the application before performing another action.</p>}
   <div className="detail-columns">
    <div><h3>Loan and lifecycle</h3>
     {field("Human decision",current.underwriterDecision)}
     {field("Lifecycle status",current.lifecycleStatus)}
     {field("Approved amount",typeof current.approvedLoanAmount==="number"?money.format(current.approvedLoanAmount):null)}
     {field("Funding mode",current.fundingMode)}
     {field("Funded amount",typeof current.fundedAmount==="number"?money.format(current.fundedAmount):null)}
     {field("Funded at",time(current.fundedAt))}
     {field("Funded by",current.fundedBy)}
     {field("Closed at",time(current.closedAt))}
     {field("Closed by",current.closedBy)}
     {field("Closure reason",current.closureReason)}
    </div>
    <div><h3>Tokenization evidence</h3>
     {token?<>{field("Saved token status",token.status)}{field("Token ID",token.tokenId)}{field("Chain ID",token.chainId)}
      {field("Contract address",token.contractAddress)}{field("Transaction hash",token.transactionHash)}
      {field("Stored audit hash",token.auditHash)}{field("Mint confirmed at",time(token.completedAt))}</>:
      <p role="status">{snapshot.token.state!=="loaded"?snapshot.token.message:"No tokenization data."}</p>}
     {token?.status==="PENDING"&&<p className="notice">A prior transaction may already have been submitted. Recovery asks AL-Core to locate the original transaction; it does not blindly mint again.</p>}
    </div>
   </div>
   <h3>Blockchain audit verification</h3>
   {audit?<div>
    {field("AL-Core verification status",audit.status)}
    {audit.detail&&<p className="core-note">{audit.detail}</p>}
    {field("Verification time",time(audit.verifiedAt))}
    {field("Verification block",audit.verificationBlockNumber)}
    {field("Transaction block",audit.transactionBlockNumber)}
    {field("Recomputed audit hash",audit.recomputedAuditHash)}
    {field("On-chain audit hash",audit.onChainAuditHash)}
    <details><summary>Individual integrity checks</summary>{Object.entries(audit.checks).map(([name,result])=>field(name.replace(/([A-Z])/g," $1").replace(/^./,c=>c.toUpperCase()),result===true?"Passed":result===false?"Mismatch":"Not checked"))}</details>
    {token&&audit.status==="VERIFIED"&&!verifiedToken(token,audit)&&<p className="auth-error" role="alert">Tokenization and verification metadata do not agree or checks are incomplete. Funding disabled.</p>}
   </div>:<p role="status">{snapshot.audit.state!=="loaded"?snapshot.audit.message:"No verification result."}</p>}
   {current.lifecycleStatus==="UNDERWRITER_APPROVED"&&!action&&<p className="notice">Funding requires a completed tokenization and matching verified audit evidence. Refresh or resolve the blockchain issue first.</p>}
   {current.lifecycleStatus==="CLOSED"&&<p className="core-note">This application is closed. No further settlement actions are available.</p>}
   {action&&<div className="section">
    <h3>{label(action,token?.status==="PENDING")}</h3>
    <p>{action==="tokenize"?"Ask AL-Core to mint or recover the approved loan token.":action==="fund"?"Record simulated disbursement of the approved amount. No real money is transferred.":"Record simulated settlement and close this funded mortgage. This cannot be undone through this screen."}</p>
    <label className="human-decision-confirm"><input type="checkbox" checked={confirmed} disabled={busy||loading||!ready} onChange={e=>setConfirmed(e.target.checked)}/>I confirm this action for application {id}.</label>
    <button className="btn primary" type="button" disabled={!confirmed||busy||loading||!ready} onClick={()=>void run()}>{busy?"Request in progress…":label(action,token?.status==="PENDING")}</button>
   </div>}
  </>}
 </section>;
}
