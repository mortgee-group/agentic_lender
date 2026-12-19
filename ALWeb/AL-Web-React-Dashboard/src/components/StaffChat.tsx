import {useEffect,useRef,useState} from "react";
import {staffHistory,sendStaffMessage,verifyConversation} from "../services/staffMessaging";
import {mergeLatest,mergeOlder,mergeMessages,normalizeMessage,type History,type StaffIdentity,type Conversation} from "../utils/staffMessaging";

type Session={controller:AbortController;reading:boolean;sending:boolean};
const explain=(e:unknown)=>e instanceof Error?e.message:"Unknown messaging error";
const time=(s:string)=>new Date(s).toLocaleString("en-IE");
export default function StaffChat({staff,conversation,onUpdated}:{staff:StaffIdentity;conversation:Conversation;onUpdated:()=>void}){
 const [history,setHistory]=useState<History|null>(null);
 const historyRef=useRef<History|null>(null);
 const session=useRef<Session|null>(null);
 const [reading,setReading]=useState(false);
 const [sending,setSending]=useState(false);
 const [ready,setReady]=useState(false);
 const [error,setError]=useState("");
 const [draft,setDraft]=useState("");
 const [uncertain,setUncertain]=useState(false);
 const [reviewed,setReviewed]=useState(false);
 const [sendNotice,setSendNotice]=useState("");
 const saveHistory=(h:History|null)=>{historyRef.current=h;setHistory(h);};
 const active=(s:Session)=>session.current===s&&!s.controller.signal.aborted;
 const read=async(s:Session,older=false):Promise<boolean>=>{
  if(!active(s)||s.reading||s.sending)return false;
  const previous=historyRef.current,cursor=older?previous?.nextCursor:undefined;
  if(older&&!cursor)return false;
  s.reading=true;setReading(true);
  try{
   const verified=await verifyConversation(staff,conversation,s.controller.signal);
   const page=await staffHistory(staff,verified,s.controller.signal,cursor??undefined);
   if(!active(s))return false;
   saveHistory(older&&previous?mergeOlder(previous,page):mergeLatest(previous,page));
   setReady(true);setError("");return true;
  }catch(e){
   if(active(s)){saveHistory(null);setReady(false);setError(explain(e));setReviewed(false);}
   return false;
  }finally{if(active(s)){s.reading=false;setReading(false);}}
 };
 useEffect(()=>{
  const s:Session={controller:new AbortController(),reading:false,sending:false};session.current=s;
  let timer:ReturnType<typeof setTimeout>|undefined,failures=0;
  const poll=async()=>{
   if(!active(s))return;
   const ok=await read(s);
   if(!active(s))return;
   failures=ok?0:Math.min(failures+1,3);
   timer=setTimeout(()=>void poll(),5000*2**failures);
  };
  void poll();
  return()=>{s.controller.abort();if(timer!==undefined)clearTimeout(timer);if(session.current===s)session.current=null;};
 },[staff.uid,staff.role,conversation.conversationId]);
 const refresh=async()=>{
  const s=session.current;if(!s)return;
  if(await read(s)){setReviewed(true);onUpdated();}
 };
 const send=async()=>{
  const s=session.current;
  if(!s||!active(s)||s.reading||s.sending||!ready||uncertain)return;
  let text:string;
  try{text=normalizeMessage(draft);}catch(e){setSendNotice(explain(e));return;}
  s.sending=true;setSending(true);setSendNotice("");setReviewed(false);
  let attempted=false;
  try{
   const verified=await verifyConversation(staff,conversation,s.controller.signal);
   if(!active(s))return;
   attempted=true;
   const sent=await sendStaffMessage(staff,verified,text,s.controller.signal);
   if(!active(s))return;
   const old=historyRef.current;if(old)saveHistory({...old,messages:mergeMessages(old.messages,[sent])});
   setDraft("");setSendNotice("Message sent.");onUpdated();
  }catch(e){
   if(active(s)){
    if(attempted){setUncertain(true);setSendNotice("Delivery could not be confirmed. Your draft is retained. Refresh history and check whether it arrived before choosing to send again. "+explain(e));}
    else{setSendNotice("Message was not submitted. "+explain(e));saveHistory(null);setReady(false);}
   }
  }finally{if(active(s)){s.sending=false;setSending(false);if(attempted)void read(s);}}
 };
 return <section className="panel pad staff-chat" aria-label="Private conversation">
  <div className="flex-between"><div><h2>Borrower conversation</h2><p className="core-note">Application {conversation.applicationId} · {conversation.conversationType==="BROKER"?"Assigned broker":"Deciding underwriter"}</p></div>
   <button type="button" className="btn secondary" disabled={reading||sending} onClick={()=>void refresh()}>Refresh messages</button>
  </div>
  {error&&<p className="auth-error" role="alert">{error} History is hidden until access can be confirmed.</p>}
  {reading&&!history&&<p role="status">Retrieving conversation history…</p>}
  {history&&<div className="staff-history" aria-label="Messages">
   {history.nextCursor&&<button type="button" className="btn secondary" disabled={reading||sending} onClick={()=>{const s=session.current;if(s)void read(s,true);}}>Load older messages</button>}
   {history.messages.length===0&&<p className="core-note">No messages yet. Start the conversation below.</p>}
   {history.messages.map(m=><div key={m.messageId} className={"staff-bubble "+(m.senderId===staff.uid?"outgoing":"incoming")}>
    <strong>{m.senderId===staff.uid?"You":"Borrower"}</strong><p>{m.message}</p><small>{time(m.createdAt)}</small>
   </div>)}
  </div>}
  {sendNotice&&<p className="notice" role="status">{sendNotice}</p>}
  {uncertain&&<div className="notice"><p>Refresh explicitly and review the conversation before unlocking the retained draft. No message is sent by unlocking.</p>
   <button type="button" className="btn secondary" disabled={!reviewed||!ready||reading||sending} onClick={()=>{setUncertain(false);setReviewed(false);setSendNotice("Draft unlocked. Send only if the previous message did not arrive.");}}>I checked the history – unlock draft</button>
  </div>}
  <form onSubmit={e=>{e.preventDefault();void send();}}>
   <label htmlFor="staff-message">Reply to borrower</label>
   <textarea id="staff-message" rows={3} value={draft} maxLength={2000} disabled={sending||uncertain} onChange={e=>setDraft(e.target.value)} placeholder="Write a message…"/>
   <div className="flex-between"><span className="core-note">{draft.length}/2000 characters</span>
    <button className="btn primary" type="submit" disabled={!ready||reading||sending||uncertain||!draft.trim()}>{sending?"Sending…":"Send message"}</button></div>
  </form>
  <p className="core-note">History refreshes automatically while this conversation is open. Do not send sensitive real-world borrower information in this prototype.</p>
 </section>;
}
