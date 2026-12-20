import {createUserWithEmailAndPassword,onAuthStateChanged,signInWithEmailAndPassword,signOut,type User} from "firebase/auth";
import {getFirebaseAuth} from "../firebase/firebase";
import {createCoreProfile,getCoreProfile,ApiError} from "./api";
import type {PortalRole} from "../types/roles";
import {verifiedProfile,registrationProfilePayload,MISSING_PROFILE_MESSAGE,type AuthUser} from "../utils/authProfile";
export type {AuthUser} from "../utils/authProfile";

function readableAuthError(error: unknown): Error {
 const code = typeof error === "object" && error !== null && "code" in error ? String(error.code) : "";
 switch (code) {
  case "auth/invalid-email": return new Error("Enter a valid email address.");
  case "auth/invalid-credential":
  case "auth/wrong-password":
  case "auth/user-not-found": return new Error("Incorrect email or password.");
  case "auth/email-already-in-use": return new Error("An account already exists for that email address. Please sign in.");
  case "auth/weak-password": return new Error("Choose a stronger password (at least 6 characters).");
  case "auth/too-many-requests": return new Error("Too many attempts. Please try again later.");
  case "auth/network-request-failed": return new Error("Unable to contact Firebase. Check your internet connection.");
  case "auth/operation-not-allowed": return new Error("Email/password authentication is disabled in Firebase.");
  default: return error instanceof Error ? error : new Error("Firebase authentication failed.");
 }
}

function identity(user:User){
 if(!user.email||getFirebaseAuth().currentUser?.uid!==user.uid)throw new Error("Firebase session is no longer valid. Sign in again.");
 return {uid:user.uid,email:user.email};
}
async function resolveUser(user:User|null):Promise<AuthUser|null>{
 if(!user)return null;
 identity(user);
 try{
  const profile=await getCoreProfile();
  return verifiedProfile(profile,identity(user));
 }catch(e){
  if(e instanceof ApiError&&e.status===404)throw new Error(MISSING_PROFILE_MESSAGE);
  throw e;
 }
}
async function safeSignOut(){
 try{await signOut(getFirebaseAuth());}catch{/* A failed sign-out must not grant UI access. */}
}
export async function login(email:string,password:string):Promise<AuthUser>{
 const auth=getFirebaseAuth();
 let signedIn=false;
 try{
  const result=await signInWithEmailAndPassword(auth,email.trim(),password);signedIn=true;
  const mapped=await resolveUser(result.user);
  if(!mapped)throw new Error(MISSING_PROFILE_MESSAGE);
  return mapped;
 }catch(error){if(signedIn)await safeSignOut();throw readableAuthError(error);}
}
function validateDetails(firstName:string,lastName:string,phoneNumber:string){
 if(!firstName.trim()||firstName.trim().length>30||!lastName.trim()||lastName.trim().length>50)
  throw new Error("Enter a first name (1–30 characters) and last name (1–50 characters).");
 if(!phoneNumber.trim()||phoneNumber.trim().length>20)throw new Error("Enter a phone number of up to 20 characters.");
}
/** Only accept the profile returned by AL-Core for the same UID and requested role. */
async function createProfile(user:User,firstName:string,lastName:string,phoneNumber:string,role:PortalRole,invitationCode:string){
 identity(user);
 try{
  const profile=await createCoreProfile(firstName,lastName,phoneNumber,role,invitationCode);
  return verifiedProfile(profile,identity(user),role);
 }catch(e){
  try{
   const profile=await getCoreProfile();
   return verifiedProfile(profile,identity(user),role);
  }catch{/* Do not delete the Firebase identity or send another POST. */}
  throw new Error("Firebase account exists, but the requested profile could not be confirmed. Use Complete signup with the same account and correct role/invitation, or contact the project team. "+(e instanceof ApiError&&e.status===403?"Staff invitation rejected.":e instanceof ApiError&&e.status===409?"A profile already exists; sign in normally.":""));
 }
}
export async function register(email:string,password:string,firstName:string,lastName:string,phoneNumber:string,role:PortalRole,invitationCode:string):Promise<AuthUser>{
 validateDetails(firstName,lastName,phoneNumber);
 registrationProfilePayload(firstName,lastName,phoneNumber,role,invitationCode);
 let created:User;
 try{created=(await createUserWithEmailAndPassword(getFirebaseAuth(),email.trim(),password)).user;}
 catch(e){throw readableAuthError(e);}
 try{return await createProfile(created,firstName,lastName,phoneNumber,role,invitationCode);}
 catch(e){await safeSignOut();throw readableAuthError(e);}
}
/** Explicit recovery for an existing Firebase identity with no AL-Core profile.
 * Existing profiles are never overwritten; staff still require AL-Core invitation validation.
 */
export async function completeSignup(email:string,password:string,firstName:string,lastName:string,phoneNumber:string,role:PortalRole,invitationCode:string):Promise<AuthUser>{
 validateDetails(firstName,lastName,phoneNumber);
 registrationProfilePayload(firstName,lastName,phoneNumber,role,invitationCode);
 let signedIn=false;
 try{
  const user=(await signInWithEmailAndPassword(getFirebaseAuth(),email.trim(),password)).user;signedIn=true;
  identity(user);
  try{
   await getCoreProfile();
   throw new Error("An AL-Core profile already exists. Sign in normally.");
  }catch(e){
   if(!(e instanceof ApiError&&e.status===404))throw e;
  }
  return await createProfile(user,firstName,lastName,phoneNumber,role,invitationCode);
 }catch(e){if(signedIn)await safeSignOut();throw readableAuthError(e);}
}
export async function getCurrentUser():Promise<AuthUser|null>{
 const auth=getFirebaseAuth();
 await auth.authStateReady();
 try{return await resolveUser(auth.currentUser);}
 catch(e){await safeSignOut();throw e;}
}
export async function logout():Promise<void>{await signOut(getFirebaseAuth());}
export function observeCurrentUser(callback:(user:AuthUser|null)=>void):()=>void{
 return onAuthStateChanged(getFirebaseAuth(),user=>{void resolveUser(user).then(callback).catch(()=>callback(null));});
}
