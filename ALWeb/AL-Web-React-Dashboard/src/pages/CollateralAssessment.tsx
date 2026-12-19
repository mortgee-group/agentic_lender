import {useEffect,useState} from "react";
import {ApiError,getCoreApplication,getCollateralEvidence,type CoreApplication,type CollateralEvidence} from "../services/api";
import type {PortalRole} from "../types/roles";

const euro=new Intl.NumberFormat("en-IE",{style:"currency",currency:"EUR",maximumFractionDigits:0});
const money=(n:number|null|undefined)=>typeof n==="number"&&Number.isFinite(n)?euro.format(n):"Not available";
const percent=(n:number|null|undefined)=>typeof n==="number"&&Number.isFinite(n)?n.toFixed(1)+"%":"Not available";
const date=(n:string|null|undefined)=>n?n.slice(0,10):"Not available";
const label=(s:string|null|undefined)=>s?s.replace(/_/g," ").toLowerCase().replace(/\b\w/g,x=>x.toUpperCase()):"Not available";
const num=(n:number|null|undefined)=>typeof n==="number"&&Number.isFinite(n)?n:null;

function DataRow({name,value,note}:{name:string;value:string;note?:string}){
 return <div className="collateral-row"><span>{name}{note&&<small>{note}</small>}</span><strong>{value}</strong></div>;
}

/** Real, read-only dossier. Do not call /assess or /underwrite here:
 * those endpoints can have persistent side effects.
 */
export default function CollateralAssessment({applicationId,role,onBack,onOpenLive}:{applicationId:string;role:PortalRole;onBack:()=>void;onOpenLive:()=>void}){
 const [record,setRecord]=useState<CoreApplication|null>(null);
 const [status,setStatus]=useState<"loading"|"loaded"|"error">("loading");
 const [error,setError]=useState("");
 const [evidence,setEvidence]=useState<CollateralEvidence|null>(null);
 const [evidenceMessage,setEvidenceMessage]=useState("");
 const [refresh,setRefresh]=useState(0);
 useEffect(()=>{
  let active=true;
  setStatus("loading");setError("");setRecord(null);setEvidence(null);setEvidenceMessage("");
  getCoreApplication(applicationId).then(async a=>{
   if(!active)return;
   if(a.applicationId!==applicationId)throw new Error("AL-Core returned a different application.");
   setRecord(a);
   try{
    const result=await getCollateralEvidence(applicationId);
    if(!active)return;
    if(result.applicationId!==a.applicationId)throw new Error("AL-Core returned evidence for a different application.");
    setEvidence(result);
   }catch(e:unknown){
    if(!active)return;
    setEvidenceMessage(e instanceof ApiError&&e.status===404?
     "No saved collateral evidence was returned. If an assessment exists, check that AL-Core has the new read endpoint and a referenced valuation.":
     e instanceof Error?e.message:"Unable to retrieve saved collateral evidence.");
   }
   if(active)setStatus("loaded");
  }).catch((e:unknown)=>{
   if(!active)return;
   setStatus("error");
   setError(e instanceof ApiError&&e.status===403?"AL-Core denied access to this application (HTTP 403).":
    e instanceof ApiError&&e.status===404?"The application was not found (HTTP 404).":
    e instanceof Error?e.message:"Unable to retrieve application.");
  });
  return()=>{active=false;};
 },[applicationId,role,refresh]);
 const a=record?.applicationId===applicationId?record:null;
 const loan=a?num(a.requestedLoanAmount):null;
 const asking=a?num(a.sellerAskingPrice):null;
 const deposit=a?num(a.deposit):null;
 const impliedLoan=asking!==null&&deposit!==null?asking-deposit:null;
 const indicativeLtv=loan!==null&&asking!==null&&asking>0?loan/asking*100:null;
 const depositPct=deposit!==null&&asking!==null&&asking>0?deposit/asking*100:null;
 const saved=evidence?.applicationId===applicationId?evidence:null;
 const predicted=num(saved?.predicted_value);
 const difference=asking!==null&&predicted!==null&&predicted>0?asking-predicted:null;
 const differencePct=difference!==null&&predicted!==null&&predicted>0?difference/predicted*100:null;
 const mlLtv=predicted!==null&&predicted>0&&loan!==null?loan/predicted*100:null;
 const monthly=num(saved?.stress_tested_repayment);
 const yearlyMortgage=monthly!==null&&monthly>=0?monthly*12:null;
 const income=num(a?.householdAnnualGrossIncome);
 const existingDebt=num(a?.existingDebtLiabilities);
 const totalService=yearlyMortgage!==null&&existingDebt!==null?yearlyMortgage+existingDebt:null;
 const derivedDti=totalService!==null&&income!==null&&income>0?totalService/income*100:null;
 const direction=difference===null?"":difference>0?" above":difference<0?" below":" equal to";
 return <section className="page active collateral-dossier">
  <div className="flex-between"><div>
   <span className="eyebrow">{role==="broker"?"Assigned client file":"Underwriter collateral review"} · Live AL-Core</span>
   <h1 className="page-title">Loan File & Collateral Assessment</h1>
   <p className="subtitle">Application {applicationId}</p></div>
   <div className="live-detail-actions">
    <button type="button" className="btn secondary" onClick={onBack}>← Back to applications</button>
    <button type="button" className="btn secondary" onClick={()=>setRefresh(i=>i+1)} disabled={status==="loading"}>Refresh record</button>
   </div>
  </div>
  {status==="loading"&&<div className="panel pad" role="status">Retrieving authorised loan file from AL-Core…</div>}
  {status==="error"&&<div className="panel pad auth-error" role="alert">{error}</div>}
  {status==="loaded"&&a&&<>
   <div className="notice"><strong>Read-only Firestore dossier.</strong> Application details and saved assessment evidence are returned by AL-Core. This page never triggers an AI assessment, changes a loan status, or records a lending decision. Any displayed calculations are clearly identified as indicative.</div>
   {evidenceMessage&&<p className="core-note" role="status">{evidenceMessage}</p>}
   <div className="grid3 portal-metrics">
    <div className="panel stat"><div className="label">Requested mortgage</div><div className="value collateral-metric">{money(loan)}</div><div className="mini">Application record</div></div>
    <div className="panel stat"><div className="label">Estimated LTV</div><div className="value collateral-metric">{percent(a.estimatedLTV)}</div><div className="mini">Stored application metric (may use asking price)</div></div>
    <div className="panel stat"><div className="label">Risk tier</div><div className="value collateral-metric">{a.riskTier??"Not assessed"}</div><div className="mini">Approval likelihood: {a.approvalLikelihood??"Not assessed"}</div></div>
   </div>
   <div className="detail-columns section">
    <div className="panel pad"><h2>Collateral & valuation</h2>
     <DataRow name="Seller asking price" value={money(asking)}/>
     <DataRow name="ML property valuation" value={money(predicted)} note="Saved AL-AI prediction, not a new inference"/>
     <DataRow name="Asking price vs ML valuation" value={difference===null?"Not available":money(Math.abs(difference))+direction+" ML value"}/>
     <DataRow name="Asking price difference (%)" value={percent(differencePct)} note="(Asking price − ML valuation) ÷ ML valuation"/>
     <DataRow name="ML-based LTV" value={percent(mlLtv)} note="Requested loan ÷ saved ML valuation"/>
     <DataRow name="Saved assessment LTV" value={percent(saved?.ltv)}/>
     <DataRow name="Valuation reference" value={saved?.valuationId??"Not available"}/>
     <DataRow name="Assessment date" value={date(saved?.assessedAt)}/>
     <DataRow name="Stored estimated LTV" value={percent(a.estimatedLTV)} note="Initial asking-price or later underwriting metric"/>
     <DataRow name="Indicative asking-price LTV" value={percent(indicativeLtv)} note="Requested loan ÷ asking price; not the ML-based LTV"/>
     <DataRow name="Deposit as % of asking price" value={percent(depositPct)} note="Calculated from application figures"/>
     <p className="core-note">The asking price is not a verified independent valuation. Stored estimated LTV may use another valuation basis and therefore differ from asking-price LTV.</p>
    </div>
    <div className="panel pad"><h2>Borrower affordability</h2>
     <DataRow name="Annual household gross income" value={money(a.householdAnnualGrossIncome)}/>
     <DataRow name="Existing debt liabilities" value={money(a.existingDebtLiabilities)} note="AL-AI assessment treats this input as annual debt service; not independently verified"/>
     <DataRow name="Requested mortgage" value={money(loan)}/>
     <DataRow name="Requested mortgage term" value={a.requestedMortgageTerm+" years"}/>
     <DataRow name="Deposit" value={money(deposit)}/>
     <DataRow name="Asking price less deposit" value={money(impliedLoan)} note="Arithmetic cross-check; not a confirmed loan amount"/>
     <DataRow name="Saved ECB benchmark rate" value={percent(saved?.ecb_benchmark_rate)}/>
     <DataRow name="Saved stress-test rate" value={percent(saved?.stress_test_rate)}/>
     <DataRow name="Stressed monthly mortgage repayment" value={money(monthly)}/>
     <DataRow name="Stressed annual mortgage repayment" value={money(yearlyMortgage)}/>
     <DataRow name="Total annual debt service (indicative)" value={money(totalService)}/>
     <DataRow name="Calculated stressed DTI" value={percent(derivedDti)} note="Annual debt service ÷ gross annual income; uses rounded saved monthly repayment"/>
     <DataRow name="Saved assessment DTI" value={income!==null&&income>0?percent(saved?.dti):"Not available"}/>
     <DataRow name="Stored underwriting DTI" value={income!==null&&income>0?percent(a.DTI):"Not available"} note="Separate from the deterministic assessment"/>
     <DataRow name="Assessment maximum borrowing estimate" value={money(saved?.max_borrowing_capacity)}/>
     <p className="core-note">Historical valuations may predate metric persistence. Missing figures remain unavailable; no rate or repayment is invented. DTI is unavailable for zero income. The assessment assumes existing debt liabilities are annual debt payments; confirm that input before relying on the calculation.</p>
    </div>
    <div className="panel pad"><h2>Property dossier</h2>
     <DataRow name="County" value={a.property?.county??"Not available"}/>
     <DataRow name="Property type" value={label(a.property?.property_type)}/>
     <DataRow name="Floor area" value={num(a.property?.floor_area)===null?"Not available":a.property.floor_area+" m²"}/>
     <DataRow name="Bedrooms" value={a.property?.bedrooms?.toString()??"Not available"}/>
     <DataRow name="Bathrooms" value={a.property?.bathrooms?.toString()??"Not available"}/>
     <DataRow name="Year built" value={a.property?.year_built?.toString()??"Not available"}/>
     <DataRow name="BER" value={a.property?.ber_rating??"Not available"}/>
    </div>
    <div className="panel pad"><h2>Application & assignment</h2>
     <DataRow name="Application ID" value={a.applicationId}/>
     <DataRow name="Lifecycle status" value={a.lifecycleStatus}/>
     <DataRow name="Submitted" value={date(a.submittedAt)}/>
     <DataRow name="Updated" value={date(a.updatedAt)}/>
     <DataRow name="Borrower UID" value={a.borrowerId}/>
     <DataRow name="Assigned broker UID" value={a.brokerId??"Not assigned"}/>
     <DataRow name="Approval likelihood" value={a.approvalLikelihood??"Not assessed"}/>
    </div>
   </div>
   <div className="panel pad section"><h2>Assessment & decision workflow</h2>
    <p>This is the read-only collateral dossier. The existing Live Application Details view provides the supported role-specific assessment and underwriting actions, and the human decision workflow.</p>
    <button type="button" className="btn primary" onClick={onOpenLive}>Open live application workflow</button>
   </div>
  </>}
 </section>;
}
