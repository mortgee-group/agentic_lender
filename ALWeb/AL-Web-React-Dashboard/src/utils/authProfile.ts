import type {PortalRole} from "../types/roles";
export type AuthUser={uid:string;email:string;username:string;role:PortalRole};
const validRole=(v:unknown):v is PortalRole=>v==="borrower"||v==="broker"||v==="underwriter";
export const MISSING_PROFILE_MESSAGE="No AL-Core profile exists for this account. Use Complete signup with your existing Firebase credentials and the intended role. Staff require a valid invitation from the project administrator.";
export function verifiedProfile(profile:unknown,identity:{uid:string;email:string},expectedRole?:PortalRole):AuthUser {
 if(!profile||typeof profile!=="object"||!("uid" in profile)||profile.uid!==identity.uid||!("role" in profile)||!validRole(profile.role))
  throw new Error("AL-Core returned an invalid or mismatched user profile.");
 if(expectedRole&&profile.role!==expectedRole)throw new Error("The confirmed profile does not match the requested role. Sign in normally or contact the project team.");
 const name="display_name" in profile&&typeof profile.display_name==="string"?profile.display_name.trim():"";
 return {uid:identity.uid,email:identity.email,username:name||identity.email,role:profile.role};
}
export function registrationProfilePayload(firstName:string,lastName:string,phoneNumber:string,role:PortalRole,invitationCode=""){
 if(!validRole(role))throw new Error("Select a valid account role.");
 if(role!=="borrower"&&!invitationCode.trim())throw new Error("Enter the staff invitation code supplied by the administrator.");
 return {first_name:firstName.trim(),last_name:lastName.trim(),phone_number:phoneNumber.trim()||null,role,...(role==="borrower"?{}:{invitation_code:invitationCode.trim()})};
}
