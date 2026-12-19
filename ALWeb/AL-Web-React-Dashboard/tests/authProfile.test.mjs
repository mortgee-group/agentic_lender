import test from "node:test";
import assert from "node:assert/strict";
import {verifiedProfile,borrowerProfilePayload} from "../src/utils/authProfile.ts";
const identity={uid:"uid-1",email:"staff@example.test"};
test("trusted backend profiles retain each supported role",()=>{
 for(const role of ["borrower","broker","underwriter"])assert.equal(verifiedProfile({uid:identity.uid,role,display_name:"Test account"},identity).role,role);
});
test("no profile or unsupported or mismatched role fails closed",()=>{
 for(const p of [null,undefined,{}, {uid:"wrong",role:"underwriter"},{uid:identity.uid,role:"admin"},{uid:identity.uid,role:null}])assert.throws(()=>verifiedProfile(p,identity));
});
test("borrower signup only accepts a confirmed borrower profile",()=>{
 for(const role of ["broker","underwriter"])assert.throws(()=>verifiedProfile({uid:identity.uid,role},identity,true));
 assert.equal(verifiedProfile({uid:identity.uid,role:"borrower"},identity,true).role,"borrower");
});
test("registration payload fixes borrower role and strips whitespace",()=>{
 assert.deepEqual(borrowerProfilePayload(" Test "," User "," 123 "),{first_name:"Test",last_name:"User",phone_number:"123",role:"borrower"});
 assert.equal(borrowerProfilePayload("a","b","").phone_number,null);
});
test("empty profile display name falls back to authenticated email, not a demo account",()=>{
 assert.equal(verifiedProfile({uid:identity.uid,role:"underwriter",display_name:" "},identity).username,identity.email);
});
