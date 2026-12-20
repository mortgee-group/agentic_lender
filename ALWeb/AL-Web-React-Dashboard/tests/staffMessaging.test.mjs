import test from "node:test";
import assert from "node:assert/strict";
import {parseContacts,parseConversation,parseInbox,parsePage,parseMessage,normalizeMessage,validateSent,mergeLatest,mergeOlder,mergeMessages} from "../src/utils/staffMessaging.ts";
const staff={uid:"staff",role:"broker"};
const contact={uid:"borrower",displayName:"Test borrower",role:"borrower",conversationType:"BROKER"};
const c={conversationId:"conv",applicationId:"app",conversationType:"BROKER",participantIds:["borrower","staff"],createdAt:"2026-01-01T10:00:00Z",updatedAt:"2026-01-01T10:00:00Z"};
const message=(id,sender="borrower",minute=0)=>({messageId:id,conversationId:c.conversationId,senderId:sender,message:"Test message",createdAt:`2026-01-01T10:${String(minute).padStart(2,"0")}:00Z`});
const page=(messages,nextCursor=null)=>({conversationId:c.conversationId,messages,nextCursor});
test("staff contacts require the matching application and role",()=>{
 assert.deepEqual(parseContacts({applicationId:"app",contacts:[contact]},"app",staff),[contact]);
 assert.deepEqual(parseContacts({applicationId:"app",contacts:[]},"app",staff),[]);
 for(const payload of [{applicationId:"wrong",contacts:[contact]},{applicationId:"app",contacts:[{...contact,conversationType:"UNDERWRITER"}]},{applicationId:"app",contacts:[{...contact,uid:"staff"}]},{applicationId:"app",contacts:[{...contact,role:"underwriter"}]}])assert.throws(()=>parseContacts(payload,"app",staff));
});
test("conversation must match application, staff role and exact participants",()=>{
 assert.deepEqual(parseConversation(c,staff,{id:"conv",appId:"app",borrowerId:"borrower"}),c);
 for(const bad of [{...c,applicationId:"wrong"},{...c,conversationType:"UNDERWRITER"},{...c,participantIds:["other","staff"]},{...c,participantIds:["borrower","other"]},{...c,participantIds:["staff","staff"]}])assert.throws(()=>parseConversation(bad,staff,{id:"conv",appId:"app",borrowerId:"borrower"}));
 assert.throws(()=>parseInbox({conversations:[c,c]},staff));
 assert.throws(()=>parseInbox({conversations:[{...c,participantIds:["other","borrower"]}]},staff));
});
test("deciding underwriter uses the independent UNDERWRITER conversation type",()=>{
 const u={uid:"staff",role:"underwriter"};
 assert.throws(()=>parseConversation(c,u));
 assert.equal(parseConversation({...c,conversationType:"UNDERWRITER"},u).conversationType,"UNDERWRITER");
});
test("history rejects mismatched conversation, sender, cursor or duplicate IDs",()=>{
 assert.equal(parsePage(page([message("1")]),c).messages.length,1);
 assert.throws(()=>parsePage({...page([]),conversationId:"wrong"},c));
 assert.throws(()=>parsePage(page([message("1","outsider")]),c));
 assert.throws(()=>parsePage(page([message("1"),message("1")]),c));
 assert.throws(()=>parsePage(page([],"repeat"),c,"repeat"));
 assert.throws(()=>parseMessage({...message("1"),conversationId:"other"},c));
});
test("latest and older history reconcile unique IDs in chronological order",()=>{
 const m1=message("1","borrower",1),m2=message("2","staff",2),m3=message("3","borrower",3);
 let h=mergeLatest(null,page([m2,m1],"older"));h=mergeLatest(h,page([m3,m2],"changed"));
 assert.deepEqual(h.messages.map(m=>m.messageId),["1","2","3"]);assert.equal(h.nextCursor,"older");
 h=mergeOlder(h,page([message("0","borrower",0),m1],null));assert.deepEqual(h.messages.map(m=>m.messageId),["0","1","2","3"]);assert.equal(h.nextCursor,null);
 assert.equal(mergeMessages([m2],[m2]).length,1);
});
test("non-overlapping newest page resets cursor instead of silently omitting a gap",()=>{
 const h=mergeLatest({messages:[message("1")],nextCursor:null},page([message("30","staff",30)],"more"));
 assert.deepEqual(h.messages.map(m=>m.messageId),["30"]);assert.equal(h.nextCursor,"more");
});
test("send validation trims input, enforces length and verifies confirmed message",()=>{
 assert.equal(normalizeMessage(" hello "),"hello");assert.throws(()=>normalizeMessage("  "));assert.throws(()=>normalizeMessage("x".repeat(2001)));
 assert.equal(validateSent(message("1","staff"),c,staff,"Test message").senderId,"staff");
 assert.throws(()=>validateSent(message("1"),c,staff,"Test message"));
 assert.throws(()=>validateSent(message("1","staff"),c,staff,"different"));
});

test("conversation preview sender must be a non-empty participant ID",()=>{
 for(const sender of [{},123,"","outsider"])assert.throws(()=>parseConversation({...c,lastMessageSenderId:sender},staff));
 for(const sender of [null,"borrower","staff"])assert.equal(parseConversation({...c,lastMessageSenderId:sender},staff).lastMessageSenderId,sender);
});
