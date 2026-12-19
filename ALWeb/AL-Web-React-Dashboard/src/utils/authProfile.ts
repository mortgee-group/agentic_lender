import type {PortalRole} from "../types/roles";
export type AuthUser={uid:string;email:string;username:string;role:PortalRole};
const validRole=(v:unknown):v is PortalRole=>v==="borrower"||v==="broker"||v==="underwriter";
export const MISSING_PROFILE_MESSAGE="No AL-Core profile exists for this account. Borrowers who have already created a Firebase account can complete borrower signup. Staff must contact an authorised project administrator.";
export function verifiedProfile(profile:unknown,identity:{uid:string;email:string},borrowerOnly=false):AuthUser {
 if(!profile||typeof profile!=="object"||!("uid" in profile)||profile.uid!==identity.uid||!("role" in profile)||!validRole(profile.role))
  throw new Error("AL-Core returned an invalid or mismatched user profile.");
 if(borrowerOnly&&profile.role!=="borrower")throw new Error("The returned profile is not a borrower profile. Sign in normally or contact the project team.");
 const name="display_name" in profile&&typeof profile.display_name==="string"?profile.display_name.trim():"";
 return {uid:identity.uid,email:identity.email,username:name||identity.email,role:profile.role};
}
export function borrowerProfilePayload(firstName:string,lastName:string,phoneNumber:string){
 return {first_name:firstName.trim(),last_name:lastName.trim(),phone_number:phoneNumber.trim()||null,role:"borrower" as const};
}
