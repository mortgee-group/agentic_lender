export type StaffRole="broker"|"underwriter";
export type ConversationType="BROKER"|"UNDERWRITER";
export type StaffIdentity={uid:string;role:StaffRole};
export type Contact={uid:string;displayName:string;role:"borrower";conversationType:ConversationType};
export type Conversation={conversationId:string;applicationId:string;conversationType:ConversationType;participantIds:string[];createdAt:string;updatedAt:string;lastMessage?:string|null;lastMessageSenderId?:string|null;lastMessageAt?:string|null};
export type Message={messageId:string;conversationId:string;senderId:string;message:string;createdAt:string};
export type MessagePage={conversationId:string;messages:Message[];nextCursor:string|null};
export type History={messages:Message[];nextCursor:string|null};
const obj=(v:unknown):v is Record<string,unknown>=>Boolean(v)&&typeof v==="object"&&!Array.isArray(v);
const str=(v:unknown):v is string=>typeof v==="string"&&v.trim().length>0;
const date=(v:unknown):v is string=>str(v)&&Number.isFinite(Date.parse(v));
export const conversationType=(role:StaffRole):ConversationType=>role==="broker"?"BROKER":"UNDERWRITER";
export function parseContacts(v:unknown,appId:string,staff:StaffIdentity):Contact[]{
 if(!obj(v)||v.applicationId!==appId||!Array.isArray(v.contacts))throw new Error("Unexpected application contacts response.");
 if(v.contacts.length>1)throw new Error("Unexpected staff contact count.");
 return v.contacts.map(c=>{
  if(!obj(c)||!str(c.uid)||c.uid===staff.uid||!str(c.displayName)||c.role!=="borrower"||c.conversationType!==conversationType(staff.role))throw new Error("Unexpected borrower contact.");
  return c as Contact;
 });
}
export function parseConversation(v:unknown,staff:StaffIdentity,expected?:{id?:string;appId?:string;borrowerId?:string}):Conversation{
 if(!obj(v)||!str(v.conversationId)||!str(v.applicationId)||v.conversationType!==conversationType(staff.role)||!Array.isArray(v.participantIds)||v.participantIds.length!==2||!v.participantIds.every(str)||new Set(v.participantIds).size!==2||!v.participantIds.includes(staff.uid)||!date(v.createdAt)||!date(v.updatedAt)||
 (expected?.id!=null&&v.conversationId!==expected.id)||(expected?.appId!=null&&v.applicationId!==expected.appId)||(expected?.borrowerId!=null&&!v.participantIds.includes(expected.borrowerId))||
 (v.lastMessage!=null&&typeof v.lastMessage!=="string")||(v.lastMessageSenderId!=null&&(!str(v.lastMessageSenderId)||!v.participantIds.includes(v.lastMessageSenderId)))||(v.lastMessageAt!=null&&!date(v.lastMessageAt)))throw new Error("Conversation identity or participants could not be verified.");
 return v as Conversation;
}
export function parseInbox(v:unknown,staff:StaffIdentity):Conversation[]{
 if(!obj(v)||!Array.isArray(v.conversations))throw new Error("Unexpected inbox response.");
 const records=v.conversations.map(c=>parseConversation(c,staff));
 if(new Set(records.map(c=>c.conversationId)).size!==records.length)throw new Error("Duplicate conversation identifiers.");
 return records.sort((a,b)=>Date.parse(b.updatedAt)-Date.parse(a.updatedAt));
}
export function parseMessage(v:unknown,conversation:Conversation):Message{
 if(!obj(v)||v.conversationId!==conversation.conversationId||!str(v.messageId)||!str(v.senderId)||!conversation.participantIds.includes(v.senderId)||!str(v.message)||!date(v.createdAt))throw new Error("Message identity or sender could not be verified.");
 return v as Message;
}
export function parsePage(v:unknown,c:Conversation,requestedCursor?:string):MessagePage{
 if(!obj(v)||v.conversationId!==c.conversationId||!Array.isArray(v.messages)||(v.nextCursor!==null&&!str(v.nextCursor))||(v.nextCursor!=null&&v.nextCursor===requestedCursor))throw new Error("Unexpected message history response.");
 const messages=v.messages.map(m=>parseMessage(m,c));
 if(new Set(messages.map(m=>m.messageId)).size!==messages.length)throw new Error("Duplicate message identifiers in history.");
 return {conversationId:c.conversationId,messages,nextCursor:v.nextCursor as string|null};
}
export function normalizeMessage(text:string):string{
 const message=text.trim();
 if(!message||Array.from(message).length>2000)throw new Error("Enter a message between 1 and 2,000 characters.");
 return message;
}
export function mergeMessages(...pages:Message[][]):Message[]{
 const map=new Map<string,Message>();
 for(const page of pages)for(const m of page)map.set(m.messageId,m);
 return [...map.values()].sort((a,b)=>Date.parse(a.createdAt)-Date.parse(b.createdAt)||a.messageId.localeCompare(b.messageId));
}
/** Preserve loaded older pages only if the latest page overlaps, avoiding silently hiding a gap after a long disconnect. */
export function mergeLatest(previous:History|null,page:MessagePage):History{
 if(!previous||!previous.messages.length||!page.messages.length||!page.messages.some(m=>previous.messages.some(old=>old.messageId===m.messageId)))return {messages:mergeMessages(page.messages),nextCursor:page.nextCursor};
 return {messages:mergeMessages(previous.messages,page.messages),nextCursor:previous.nextCursor};
}
export const mergeOlder=(previous:History,page:MessagePage):History=>({messages:mergeMessages(previous.messages,page.messages),nextCursor:page.nextCursor});
export const validateSent=(v:unknown,c:Conversation,staff:StaffIdentity,draft:string):Message=>{
 const m=parseMessage(v,c);
 if(m.senderId!==staff.uid||m.message!==draft)throw new Error("The send response could not be confirmed.");
 return m;
};
