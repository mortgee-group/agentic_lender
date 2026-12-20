import { useState, type FormEvent } from "react";
import { login, register, completeSignup, type AuthUser } from "../services/auth";

import type {PortalRole} from "../types/roles";

type Mode="login"|"register"|"complete";
export default function Login({onLogin,initialError=""}: {onLogin: (user: AuthUser) => void;initialError?:string}) {
 const [mode,setMode]=useState<Mode>("login");
 const [email,setEmail]=useState("");
 const [firstName,setFirstName]=useState("");
 const [lastName,setLastName]=useState("");
 const [phoneNumber,setPhoneNumber]=useState("");
 const [password,setPassword]=useState("");
 const [confirmPassword,setConfirmPassword]=useState("");
 const [role,setRole]=useState<PortalRole>("borrower");
 const [invitationCode,setInvitationCode]=useState("");
 const [loading,setLoading]=useState(false);
 const [error,setError]=useState(initialError);

 const switchMode=(next:Mode)=>{
  if(loading)return;
  setMode(next);setError("");setPassword("");setConfirmPassword("");setRole("borrower");setInvitationCode("");
 };

 async function handleSubmit(event:FormEvent<HTMLFormElement>){
  event.preventDefault();setError("");
  if(mode==="register"&&password!==confirmPassword){
   setError("Passwords do not match.");return;
  }
  setLoading(true);
  try{
   const user=mode==="register"
    ? await register(email.trim(),password,firstName,lastName,phoneNumber,role,invitationCode)
    : mode==="complete"?await completeSignup(email.trim(),password,firstName,lastName,phoneNumber,role,invitationCode)
    : await login(email.trim(),password);
   onLogin(user);
  }catch(err){setError(err instanceof Error?err.message:"Unable to complete authentication");}
  finally{setLoading(false);setInvitationCode("");}
 }

 return <main className="auth-shell"><section className="auth-card panel" aria-labelledby="login-title">
  <div className="auth-brand"><span className="mark">⌂</span><span>Agentic Lender</span></div>
  <div className="eyebrow">BORROWER · BROKER · UNDERWRITER PORTAL</div>
  <div className="auth-mode-switch" role="group" aria-label="Account access">
   <button type="button" className={mode==="login"?"active":""} aria-pressed={mode==="login"} onClick={()=>switchMode("login")} disabled={loading}>Sign in</button>
   <button type="button" className={mode==="register"?"active":""} aria-pressed={mode==="register"} onClick={()=>switchMode("register")} disabled={loading}>Register</button>
  </div>
  <h1 id="login-title">{mode==="register"?"Create an account":mode==="complete"?"Complete signup":"Sign in"}</h1>
  <p className="auth-description">{mode==="register"?"Create a development account. Broker and underwriter accounts require an invitation from the project administrator.":mode==="complete"?"Use the same Firebase email and password if your profile was not created. Select the intended role and provide a staff invitation if required.":"Sign in to your mortgage application workspace."}</p>
  <form onSubmit={handleSubmit}>
   {mode!=="login"&&<>
    <div className="field"><label htmlFor="auth-role">Account role</label><select id="auth-role" value={role} onChange={e=>{setRole(e.target.value as PortalRole);setInvitationCode("");}} disabled={loading}><option value="borrower">Borrower</option><option value="broker">Mortgage Broker</option><option value="underwriter">Underwriter</option></select></div>
    {role!=="borrower"&&<div className="field"><label htmlFor="auth-invitation">Staff invitation code</label><input id="auth-invitation" name="invitationCode" type="password" autoComplete="off" value={invitationCode} onChange={e=>setInvitationCode(e.target.value)} required disabled={loading}/></div>}
    <div className="field"><label htmlFor="auth-first-name">First name</label><input id="auth-first-name" name="firstName" autoComplete="given-name" value={firstName} onChange={e=>setFirstName(e.target.value)} maxLength={30} required disabled={loading}/></div>
    <div className="field"><label htmlFor="auth-last-name">Last name</label><input id="auth-last-name" name="lastName" autoComplete="family-name" value={lastName} onChange={e=>setLastName(e.target.value)} maxLength={50} required disabled={loading}/></div>
    <div className="field"><label htmlFor="auth-phone">Phone number</label><input id="auth-phone" name="phoneNumber" type="tel" autoComplete="tel" value={phoneNumber} onChange={e=>setPhoneNumber(e.target.value)} maxLength={20} required disabled={loading}/></div>
   </>}
   <div className="field"><label htmlFor="auth-email">Email address</label><input id="auth-email" name="email" type="email" autoComplete="email" value={email} onChange={e=>setEmail(e.target.value)} required autoFocus/></div>
   <div className="field"><label htmlFor="auth-password">Password</label><input id="auth-password" name="password" type="password" autoComplete={mode==="register"?"new-password":"current-password"} minLength={mode==="register"?6:undefined} value={password} onChange={e=>setPassword(e.target.value)} required/></div>
   {mode==="register"&&<>
    <div className="field"><label htmlFor="auth-confirm">Confirm password</label><input id="auth-confirm" name="confirmPassword" type="password" autoComplete="new-password" minLength={6} value={confirmPassword} onChange={e=>setConfirmPassword(e.target.value)} required/></div>
    <div className="notice auth-demo-notice">Staff invitations are validated by AL-Core. Use fictional information only.</div>
   </>}
   {error&&<div className="auth-error" role="alert">{error}</div>}
   <button className="btn primary auth-submit" type="submit" disabled={loading}>{loading?(mode==="register"?"Creating account…":mode==="complete"?"Completing signup…":"Signing in…"):(mode==="register"?"Create account":mode==="complete"?"Complete signup":"Sign in")}</button>
  </form>
  {mode==="login"&&<button type="button" className="btn secondary" disabled={loading} onClick={()=>switchMode("complete")}>Complete signup</button>}
  <div className="auth-hint"><strong>Firebase email/password authentication.</strong> Staff registration requires a valid invitation. Use fictional information only.</div>
 </section><p className="auth-footer">AL-Web · College group project · Fictional application data</p></main>;
}
