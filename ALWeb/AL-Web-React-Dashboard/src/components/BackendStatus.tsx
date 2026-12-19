import { useCallback, useEffect, useState } from "react";
import type { AuthUser } from "../services/auth";
import {API_BASE_URL,ApiError,checkBackendHealth,getCoreProfile,getCoreRoleAccess,verifyCoreAuthentication,type CoreProfile} from "../services/api";

type Step={state:"checking"|"ok"|"missing"|"error";text:string};
const pending:Step={state:"checking",text:"Checking…"};
export default function BackendStatus({user}:{user:AuthUser}) {
 const [health,setHealth]=useState<Step>(pending);
 const [identity,setIdentity]=useState<Step>(pending);
 const [profile,setProfile]=useState<CoreProfile|null>(null);
 const [profileStep,setProfileStep]=useState<Step>(pending);
 const [roleStep,setRoleStep]=useState<Step>(pending);


 const check=useCallback(async()=>{
  setHealth(pending);setIdentity(pending);setProfile(null);setProfileStep(pending);setRoleStep(pending);
  try{
   const ok=await checkBackendHealth();
   setHealth({state:ok?"ok":"error",text:ok?"Connected":"Unexpected health response"});
  }catch(e){setHealth({state:"error",text:e instanceof Error?e.message:"Unreachable"});}
  try{
   const result=await verifyCoreAuthentication();
   if(result.uid!==user.uid)throw new Error("Backend UID did not match Firebase UID");
   setIdentity({state:"ok",text:"Firebase ID token verified"});
  }catch(e){
   setIdentity({state:"error",text:e instanceof Error?e.message:"Token verification failed"});
   setProfileStep({state:"missing",text:"Not checked"});setRoleStep({state:"missing",text:"Not checked"});return;
  }
  try{
   const p=await getCoreProfile();
   if(p.uid!==user.uid||p.role!==user.role)throw new Error("Profile changed or does not match the session. Sign out and sign in again.");
   setProfile(p);
   setProfileStep({state:"ok",text:`Found: ${p.role}`});
   try{
    await getCoreRoleAccess(p.role);
    setRoleStep({state:"ok",text:`${p.role} endpoint permitted`});
   }catch(e){setRoleStep({state:"error",text:e instanceof Error?e.message:"Role check failed"});}
  }catch(e){
   if(e instanceof ApiError && e.status===404){
    setProfileStep({state:"missing",text:"No Firestore profile (HTTP 404)"});
    setRoleStep({state:"missing",text:"Requires a Firestore profile"});
   }else{
    setProfileStep({state:"error",text:e instanceof Error?e.message:"Profile error"});
    setRoleStep({state:"missing",text:"Not checked"});
   }
  }
 },[user.uid,user.role]);
 useEffect(()=>{void check();},[check]);
 return <section className="panel pad core-status section" aria-label="AL-Core API connection">
  <div className="flex-between"><div><h2>AL-Core connection</h2><p className="core-host">{API_BASE_URL}</p></div>
   <button className="btn secondary" type="button" onClick={()=>void check()}>Recheck</button></div>
  <div className="core-status-grid">
   <div><strong>Backend health</strong><span data-state={health.state}>{health.text}</span></div>
   <div><strong>Firebase token</strong><span data-state={identity.state}>{identity.text}</span></div>
   <div><strong>Firestore profile</strong><span data-state={profileStep.state}>{profileStep.text}</span></div>
   <div><strong>Backend permission</strong><span data-state={roleStep.state}>{roleStep.text}</span></div>
  </div>
  <p className="core-note">Session role: <strong>{user.role}</strong>. {profile?<>Verified AL-Core role: <strong>{profile.role}</strong>.</>:<>AL-Core permissions require a valid backend profile.</>}</p>
  {profileStep.state==="missing"&&identity.state==="ok"&&<p role="alert" className="core-note">No backend profile was found. Sign out and contact a project administrator for staff provisioning. Borrowers can complete signup from the sign-in screen.</p>}
 </section>;
}
