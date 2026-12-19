import {useState} from "react";
import StaffMessages from "../pages/StaffMessages";
import type {StaffRole} from "../utils/staffMessaging";
export default function ApplicationMessaging({applicationId,role}:{applicationId:string;role:StaffRole}){
 const [open,setOpen]=useState(false);
 return <section className="panel pad section" aria-label="Application messaging">
  <div className="flex-between"><div><h2>Borrower messaging</h2><p className="core-note">Contact permissions are checked by AL-Core before opening a private conversation.</p></div>
   <button type="button" className="btn secondary" aria-expanded={open} onClick={()=>setOpen(v=>!v)}>{open?"Close messaging":"Open messaging"}</button></div>
  {open&&<StaffMessages key={applicationId} role={role} applicationId={applicationId}/>}
 </section>;
}
