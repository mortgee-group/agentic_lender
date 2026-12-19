import {getFirebaseAuth} from "../firebase/firebase";
import {coreRequest,type CoreApplication} from "./api";
import {parseContacts,parseConversation,parseInbox,parsePage,normalizeMessage,validateSent,conversationType,type StaffIdentity,type StaffRole,type Contact,type Conversation} from "../utils/staffMessaging";

const currentUid=()=>getFirebaseAuth().currentUser?.uid;
export async function verifyStaff(role:StaffRole,signal?:AbortSignal):Promise<StaffIdentity>{
 const uid=currentUid();
 if(!uid)throw new Error("Sign in to Firebase first.");
 const profile=await coreRequest<{uid:string;role:string}>("/users/me",{signal});
 if(profile.uid!==uid||profile.role!==role||currentUid()!==uid||signal?.aborted)throw new Error("A verified AL-Core staff profile is required.");
 return {uid,role};
}
async function request(staff:StaffIdentity,path:string,options:RequestInit={}):Promise<unknown>{
 if(currentUid()!==staff.uid||options.signal?.aborted)throw new Error("Messaging session is no longer active.");
 const result=await coreRequest<unknown>(path,options);
 if(currentUid()!==staff.uid||options.signal?.aborted)throw new Error("Messaging session is no longer active.");
 return result;
}
const appPath=(id:string)=>`/applications/${encodeURIComponent(id)}`;
const convPath=(id:string)=>`/conversations/${encodeURIComponent(id)}`;
export async function staffApplications(staff:StaffIdentity,signal:AbortSignal){
 const v=await request(staff,"/applications",{signal});
 if(!Array.isArray(v)||!v.every(a=>a&&typeof a.applicationId==="string"&&a.applicationId))throw new Error("Unexpected application list.");
 return v as CoreApplication[];
}
export async function staffInbox(staff:StaffIdentity,signal?:AbortSignal){return parseInbox(await request(staff,"/conversations",{signal}),staff);}
export async function staffContacts(staff:StaffIdentity,appId:string,signal:AbortSignal){return parseContacts(await request(staff,appPath(appId)+"/contacts",{signal}),appId,staff);}
export async function openStaffConversation(staff:StaffIdentity,appId:string,contact:Contact,signal:AbortSignal){
 if(contact.role!=="borrower"||contact.conversationType!==conversationType(staff.role))throw new Error("Unexpected contact.");
 return parseConversation(await request(staff,appPath(appId)+"/conversations",{method:"POST",body:JSON.stringify({conversationType:contact.conversationType}),signal}),staff,{appId,borrowerId:contact.uid});
}
export async function verifyConversation(staff:StaffIdentity,c:Conversation,signal:AbortSignal){
 const borrowerId=c.participantIds.find(id=>id!==staff.uid);
 return parseConversation(await request(staff,convPath(c.conversationId),{signal}),staff,{id:c.conversationId,appId:c.applicationId,borrowerId});
}
export async function staffHistory(staff:StaffIdentity,c:Conversation,signal:AbortSignal,cursor?:string){
 const query=new URLSearchParams({limit:"30"});if(cursor)query.set("cursor",cursor);
 return parsePage(await request(staff,convPath(c.conversationId)+"/messages?"+query,{signal}),c,cursor);
}
export async function sendStaffMessage(staff:StaffIdentity,c:Conversation,text:string,signal:AbortSignal){
 const message=normalizeMessage(text);
 // AL-Core assigns sender and timestamp. Never retry a write automatically.
 return validateSent(await request(staff,convPath(c.conversationId)+"/messages",{method:"POST",body:JSON.stringify({message}),signal}),c,staff,message);
}
