import {useState} from "react";
import {runCorePortfolioStress,type PortfolioStressResponse} from "../services/portfolioStress";
import {riskDistribution} from "../utils/livePortfolioStress";
const money=new Intl.NumberFormat("en-IE",{style:"currency",currency:"EUR",maximumFractionDigits:0});
const pct=(n:number)=>n.toFixed(1)+"%";

export default function PortfolioStressTesting(){
 const [rate,setRate]=useState(3.75);
 const [shock,setShock]=useState(200);
 const [drop,setDrop]=useState(10);
 const [data,setData]=useState<PortfolioStressResponse|null>(null);
 const [working,setWorking]=useState(false);
 const [error,setError]=useState("");
 const runScenario=async()=>{
  if(working)return;
  if(!Number.isFinite(rate)||rate<0||rate>30){setError("Enter an assumed annual rate from 0% to 30%.");return;}
  setWorking(true);setError("");setData(null);
  try{
   const result=await runCorePortfolioStress({current_rate_pct:rate,rate_shock_bps:shock,property_drop_pct:drop});
   if(result.current_rate_pct!==rate||result.rate_shock_bps!==shock||result.property_drop_pct!==drop||
      !Array.isArray(result.results)||!Array.isArray(result.skipped)||result.summary?.total!==result.results.length)
    throw new Error("AL-Core returned an unexpected scenario response.");
   riskDistribution(result.results);
   setData(result);
  }catch(cause){setError(cause instanceof Error?cause.message:"Unable to run the AL-AI portfolio scenario.");}
  finally{setWorking(false);}
 };
 const stale=data!==null&&(data.current_rate_pct!==rate||data.rate_shock_bps!==shock||data.property_drop_pct!==drop);
 const {riskBefore,riskAfter,totalLoan}=riskDistribution(data?.results??[]);
 const maxCount=Math.max(1,...riskBefore,...riskAfter);
 return <section className="portfolio-stress" aria-label="Portfolio-wide stress testing">
  <section className="panel pad"><h2>Portfolio-wide scenario</h2>
   <p className="core-note">AL-Core reads the currently accessible active applications (Applied, AI Deliberated or Underwriter Approved). AL-AI predicts property values using its Random Forest model. Funded and Closed applications are excluded. The common base rate is a scenario assumption, not a contractual rate.</p>
   <div className="stress-fields">
    <div className="field"><label htmlFor="portfolio-rate">Assumed annual mortgage rate (%)</label>
     <input id="portfolio-rate" type="number" min="0" max="30" step="0.25" value={Number.isNaN(rate)?"":rate}
      onChange={e=>setRate(e.target.valueAsNumber)}/></div>
    <div className="field"><label htmlFor="portfolio-bps">Interest-rate shock: +{shock} bps</label>
     <input id="portfolio-bps" type="range" min="0" max="500" step="25" value={shock} onChange={e=>setShock(Number(e.target.value))}/></div>
    <div className="field"><label htmlFor="portfolio-downturn">Property market downturn: {drop}%</label>
     <input id="portfolio-downturn" type="range" min="0" max="50" step="5" value={drop} onChange={e=>setDrop(Number(e.target.value))}/></div>
   </div>
   <div className="stress-shortcuts" aria-label="Rate shock presets">{[0,100,200,300].map(n=>
    <button type="button" key={n} className="btn secondary" aria-pressed={shock===n} onClick={()=>setShock(n)}>+{n} bps</button>)}</div>
   <div className="stress-shortcuts" aria-label="Property downturn presets">{[0,10,20,30].map(n=>
    <button type="button" key={n} className="btn secondary" aria-pressed={drop===n} onClick={()=>setDrop(n)}>{n}% drop</button>)}</div>
   {working&&<p role="status" className="core-note">AL-AI is evaluating the active portfolio…</p>}
   {error&&<p role="alert" className="auth-error">{error}</p>}
   <button type="button" className="btn primary" disabled={working} onClick={()=>void runScenario()}>{working?"Running scenario…":"Run portfolio stress test"}</button>
   {stale&&<p className="core-note" role="status">Inputs changed. Run again to refresh the portfolio snapshot and scenario results.</p>}
  </section>
  {data&&<section aria-label="Portfolio scenario results">
   <div className="panel pad section">
    <h2>Portfolio results <span className="stress-result-sub">+{data.rate_shock_bps} bps · {data.property_drop_pct}% property downturn · {data.current_rate_pct.toFixed(2)}% assumed base rate</span></h2>
    <div className="portfolio-metrics">
     <div><span>Applications tested</span><strong>{data.results.length}</strong></div>
     <div><span>Unaffordable after shock</span><strong>{data.summary.become_unaffordable}</strong></div>
     <div><span>LTV above 90%</span><strong>{data.summary.ltv_breaches_90}</strong></div>
     <div><span>LTV above 100%</span><strong>{data.summary.ltv_breaches_100}</strong></div>
    </div>
    <p className="core-note">Accessible valid application records: {data.accessibleCount}. Active at run: {data.activeCount}. Funded/Closed excluded: {data.excludedClosedCount}. Unsupported or invalid active records skipped: {data.skipped.length}. Total tested principal (asking price less deposit): {money.format(totalLoan)}.</p>
    {data.skipped.length>0&&<details><summary>Skipped applications ({data.skipped.length})</summary><ul>{data.skipped.map(item=><li key={item.applicationId}>{item.applicationId}: {item.reason}</li>)}</ul></details>}
    {data.results.length===0&&<p className="core-note">No valid active applications available for this scenario.</p>}
   </div>
   {data.results.length>0&&<>
    <div className="panel pad section">
     <h2>Risk rating distribution</h2>
     <p className="core-note">Number of mortgage applications in each calculated risk tier before and after the scenario.</p>
     <div className="portfolio-chart-legend"><span className="portfolio-key original"/>Original <span className="portfolio-key stressed"/>Stressed</div>
     <div className="portfolio-chart" role="img" aria-label={`Risk tier chart. Original counts: ${riskBefore.join(", ")}. Stressed counts: ${riskAfter.join(", ")}.`}>
      {[1,2,3,4,5].map((tier,i)=><div className="portfolio-chart-row" key={tier}>
       <strong>Tier {tier}</strong><div className="portfolio-chart-bars">
        <div className="portfolio-chart-track"><div className="portfolio-chart-bar original" style={{width:`${riskBefore[i]/maxCount*100}%`}}/><span>{riskBefore[i]}</span></div>
        <div className="portfolio-chart-track"><div className="portfolio-chart-bar stressed" style={{width:`${riskAfter[i]/maxCount*100}%`}}/><span>{riskAfter[i]}</span></div>
       </div>
      </div>)}
     </div>
    </div>
    <div className="panel section live-applications">
     <div className="table-head"><div><h2>Application-level scenario results</h2><p className="live-applications-caption">AL-AI ML-backed calculations, not official lending decisions</p></div></div>
     <div className="table-wrap"><table><thead><tr><th>Application</th><th>County</th><th>Principal</th><th>Stressed repayment / month</th><th>Stressed DTI</th><th>Stressed LTV</th><th>Original risk</th><th>Stressed risk</th><th>Classification</th></tr></thead>
      <tbody>{data.results.map(r=><tr key={r.applicationId}><td className="strong">{r.applicationId}</td><td>{r.county}</td><td>{money.format(r.principal)}</td><td>{money.format(r.stressed_repayment)}</td><td>{pct(r.stressed_dti)}</td><td>{pct(r.stressed_ltv)}</td><td>{r.original_risk_rating}</td><td>{r.stressed_risk_rating}</td><td>{r.verdict}</td></tr>)}</tbody>
     </table></div>
    </div>
   </>}
   <p className="core-note">AL-AI uses fresh ML predictions for the scenarios, not a historical valuation or a contractual rate. Existing debt is treated as annual payments. The unaffordable count is the number classified unaffordable after the shock, not necessarily newly unaffordable. No Firestore values are updated and no lending decision is made.</p>
  </section>}
 </section>;
}
