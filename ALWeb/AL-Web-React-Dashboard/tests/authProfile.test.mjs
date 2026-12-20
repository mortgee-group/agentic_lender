import test from "node:test";
import assert from "node:assert/strict";
import {verifiedProfile,registrationProfilePayload} from "../src/utils/authProfile.ts";
const identity={uid:"uid-1",email:"staff@example.test"};
test("trusted backend profiles retain each supported role",()=>{
 for(const role of ["borrower","broker","underwriter"])assert.equal(verifiedProfile({uid:identity.uid,role,display_name:"Test account"},identity).role,role);
});
test("no profile or unsupported or mismatched role fails closed",()=>{
 for(const p of [null,undefined,{}, {uid:"wrong",role:"underwriter"},{uid:identity.uid,role:"admin"},{uid:identity.uid,role:null}])assert.throws(()=>verifiedProfile(p,identity));
});
test("signup accepts only a confirmed profile matching the requested role",()=>{
 for(const intended of ["borrower","broker","underwriter"]){
  for(const role of ["borrower","broker","underwriter"]){
   if(role===intended)assert.equal(verifiedProfile({uid:identity.uid,role},identity,intended).role,role);
   else assert.throws(()=>verifiedProfile({uid:identity.uid,role},identity,intended));
  }
 }
});
test("borrower payload omits invitation even when a value was supplied",()=>{
 assert.deepEqual(registrationProfilePayload(" Test "," User "," 123 ","borrower","unused"),{first_name:"Test",last_name:"User",phone_number:"123",role:"borrower"});
 assert.equal(registrationProfilePayload("a","b","","borrower").phone_number,null);
});
test("empty profile display name falls back to authenticated email, not a demo account",()=>{
 assert.equal(verifiedProfile({uid:identity.uid,role:"underwriter",display_name:" "},identity).username,identity.email);
});

test("staff registration forwards only the entered invitation and requested role",()=>{
 for(const role of ["broker","underwriter"])assert.deepEqual(registrationProfilePayload(" A "," B ","",role," example-invitation "),{first_name:"A",last_name:"B",phone_number:null,role,invitation_code:"example-invitation"});
});
test("missing staff invitation and invalid role are rejected before creating identity",()=>{
 for(const role of ["broker","underwriter"])for(const code of ["","   "])assert.throws(()=>registrationProfilePayload("A","B","",role,code));
 assert.throws(()=>registrationProfilePayload("A","B","","admin","example"));
});
