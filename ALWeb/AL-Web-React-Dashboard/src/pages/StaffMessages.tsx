import {useEffect,useRef,useState} from "react";
import StaffChat from "../components/StaffChat";
import {verifyStaff,staffApplications,staffInbox,staffContacts,openStaffConversation} from "../services/staffMessaging";
import {ApiError,type CoreApplication} from "../services/api";
import type {StaffRole,StaffIdentity,Conversation,Contact} from "../utils/staffMessaging";
import "../styles/staff-messaging.css";

const describe=(e:unknown)=>e instanceof Error?e.message:"Unknown messaging error";
function Workspace({staff,applicationId}:{staff:StaffIdentity;applicationId?:string}){
 const [inbox,setInbox]=useState<Conversation[]>([]);
 const [inboxError,setInboxError]=useState("");
 const [inboxLoading,setInboxLoading]=useState(!applicationId);
 const [inboxReload,setInboxReload]=useState(0);
 const [applications,setApplications]=useState<CoreApplication[]>([]);
 const [appError,setAppError]=useState("");
 const [selectedApp,setSelectedApp]=useState(applicationId??"");
 const [contacts,setContacts]=useState<Contact[]>([]);
 const [contactsFor,setContactsFor]=useState("");
 const [contactsState,setContactsState]=useState<"idle"|"loading"|"loaded"|"error">("idle");
 const [contactError,setContactError]=useState("");
 const [contactReload,setContactReload]=useState(0);
 const [conversation,setConversation]=useState<Conversation|null>(null);
 const [opening,setOpening]=useState(false);
 const [openError,setOpenError]=useState("");
 const start=useRef<AbortController|null>(null);
 const alive=useRef(false);
 useEffect(()=>{alive.current=true;return()=>{alive.current=false;start.current?.abort();start.current=null;};},[]);
 useEffect(()=>{
  if(applicationId)return;
  const controller=new AbortController();setInboxLoading(true);setInboxError("");setAppError("");
  staffInbox(staff,controller.signal).then(result=>{if(!controller.signal.aborted)setInbox(result);}).catch(e=>{if(!controller.signal.aborted){setInbox([]);setInboxError(describe(e));}}).finally(()=>{if(!controller.signal.aborted)setInboxLoading(false);});
  staffApplications(staff,controller.signal).then(result=>{if(!controller.signal.aborted)setApplications(result);}).catch(e=>{if(!controller.signal.aborted){setApplications([]);setAppError(describe(e));}});
  return()=>controller.abort();
 },[staff.uid,staff.role,applicationId,inboxReload]);
 useEffect(()=>{
  const c=new AbortController();setContacts([]);setContactsFor("");setContactError("");setOpenError("");
  if(!selectedApp){setContactsState("idle");return;}
  setContactsState("loading");
  staffContacts(staff,selectedApp,c.signal).then(result=>{if(!c.signal.aborted){setContacts(result);setContactsFor(selectedApp);setContactsState("loaded");}}).catch(e=>{
   if(c.signal.aborted)return;
   setContactsState("error");
   setContactError(e instanceof ApiError&&e.status===403?"Messaging is not available for this application and staff account. Normal portfolio access is unaffected.":describe(e));
  });
  return()=>c.abort();
 },[staff.uid,staff.role,selectedApp,contactReload]);
 const selectApp=(id:string)=>{start.current?.abort();start.current=null;setOpening(false);setConversation(null);setContacts([]);setContactsFor("");setContactsState("idle");setOpenError("");setSelectedApp(id);};
 const open=async(contact:Contact)=>{
  if(start.current||!selectedApp||contactsFor!==selectedApp||contactsState!=="loaded"||!contacts.some(c=>c.uid===contact.uid))return;
  const controller=new AbortController();start.current=controller;setOpening(true);setOpenError("");
  try{
   const result=await openStaffConversation(staff,selectedApp,contact,controller.signal);
   if(alive.current&&!controller.signal.aborted){setConversation(result);setInboxReload(n=>n+1);}
  }catch(e){if(alive.current&&!controller.signal.aborted)setOpenError(describe(e));}
  finally{if(start.current===controller){start.current=null;if(alive.current)setOpening(false);}}
 };
 return <div className={applicationId?"staff-messaging":"staff-messaging staff-messaging-layout"}>
  <div className="staff-inbox">
   {!applicationId&&<section className="panel pad">
    <div className="flex-between"><h2>Inbox</h2><button className="btn secondary" type="button" disabled={inboxLoading} onClick={()=>setInboxReload(n=>n+1)}>Refresh inbox</button></div>
    {inboxLoading&&<p role="status">Loading authorised conversations…</p>}
    {inboxError&&<p role="alert" className="auth-error">{inboxError}</p>}
    {!inboxLoading&&!inboxError&&!inbox.length&&<p className="core-note">No conversations yet.</p>}
    <div className="staff-conversation-list">{inbox.map(c=><button type="button" key={c.conversationId} aria-pressed={conversation?.conversationId===c.conversationId} onClick={()=>{start.current?.abort();start.current=null;setOpening(false);setConversation(c);setOpenError("");}}>
     <strong>Application {c.applicationId}</strong><span>{c.lastMessage??"No messages yet"}</span><small>{new Date(c.updatedAt).toLocaleString("en-IE")}</small>
    </button>)}</div>
   </section>}
   <section className="panel pad section">
    <h2>{applicationId?"Contact borrower":"Start a conversation"}</h2>
    {!applicationId&&<div className="field"><label htmlFor="messaging-app">Application</label>
     <select id="messaging-app" value={selectedApp} onChange={e=>selectApp(e.target.value)}>
      <option value="">Select an application</option>{applications.map(a=><option key={a.applicationId} value={a.applicationId}>{a.applicationId} · {a.property?.county??"Unknown county"}</option>)}
     </select>{appError&&<p role="alert" className="auth-error">{appError}</p>}</div>}
    <p className="core-note">Only the assigned broker or the underwriter who recorded the final decision is eligible to contact this borrower.</p>
    {contactsState==="loading"&&<p role="status">Checking contact permissions…</p>}
    {contactsState==="error"&&<p role="alert" className="auth-error">{contactError}</p>}
    {contactsState==="loaded"&&contacts.length===0&&<p className="core-note">No eligible borrower contact.</p>}
    {contactsFor===selectedApp&&contacts.map(c=><button key={c.uid} type="button" className="btn primary" disabled={opening||contactsState!=="loaded"} onClick={()=>void open(c)}>{opening?"Opening…":`Open conversation with ${c.displayName}`}</button>)}
    {selectedApp&&<button type="button" className="btn secondary" disabled={opening||contactsState==="loading"} onClick={()=>setContactReload(n=>n+1)}>Refresh contacts</button>}
    {openError&&<p className="auth-error" role="alert">{openError}</p>}
   </section>
  </div>
  {conversation?<StaffChat key={conversation.conversationId} staff={staff} conversation={conversation} onUpdated={()=>setInboxReload(n=>n+1)}/>:!applicationId&&<section className="panel pad staff-chat"><h2>Messages</h2><p className="core-note">Select an existing conversation or contact an eligible borrower to start.</p></section>}
 </div>;
}
export default function StaffMessages({role,applicationId}:{role:StaffRole;applicationId?:string}){
 const [staff,setStaff]=useState<StaffIdentity|null>(null);
 const [error,setError]=useState("");
 const [loading,setLoading]=useState(true);
 const [retry,setRetry]=useState(0);
 useEffect(()=>{
  const c=new AbortController();setStaff(null);setLoading(true);setError("");
  verifyStaff(role,c.signal).then(result=>{if(!c.signal.aborted)setStaff(result);}).catch(e=>{if(!c.signal.aborted)setError(describe(e));}).finally(()=>{if(!c.signal.aborted)setLoading(false);});
  return()=>c.abort();
 },[role,retry,applicationId]);
 return <section className={applicationId?"section":"page active"} aria-label="Staff messaging">
  {!applicationId&&<><h1 className="page-title">Messages</h1><p className="subtitle">Private application-related borrower conversations.</p></>}
  {loading&&<p role="status">Verifying staff profile…</p>}
  {error&&<div className="panel pad" role="alert"><p className="auth-error">{error}</p><button className="btn secondary" type="button" onClick={()=>setRetry(n=>n+1)}>Retry verification</button></div>}
  {staff&&<Workspace key={staff.uid+":"+role+":"+(applicationId??"inbox")} staff={staff} applicationId={applicationId}/>}
 </section>;
}
