import {useEffect,useState} from "react";
import Login from "./pages/Login";
import {getCurrentUser,logout as logoutRequest,type AuthUser} from "./services/auth";
import Sidebar,{type Page} from "./components/Sidebar";
import Header from "./components/Header";
import StaffMessages from "./pages/StaffMessages";
import BackendStatus from "./components/BackendStatus";
import LiveApplications from "./components/LiveApplications";
import LoanPipeline from "./pages/LoanPipeline";
import LiveApplicationDetail from "./pages/LiveApplicationDetail";
import CollateralAssessment from "./pages/CollateralAssessment";
import NewMortgageApplication from "./pages/NewMortgageApplication";
import AIAuditConsole from "./pages/AIAuditConsole";
import PortalPlaceholder,{type PortalFeature} from "./pages/PortalPlaceholder";
import StressTesting from "./pages/StressTesting";
import DecisionExports from "./pages/DecisionExports";
import About from "./pages/About";
const labels:Record<Page,string>={"system-status":"AL-Core Connection Status","live-detail":"Live Application Details","collateral":"Loan File & Collateral Assessment","new-application":"New Mortgage Application",portal:"Dashboard",pipeline:"Loan Pipeline",files:"Loan Files","file-detail":"Loan File Details",audit:"AI Audit & Deliberation",stress:"Stress Testing",settlement:"Settlement & Export",messages:"Messages",about:"About Agentic Lender"};
const features:PortalFeature[]=[];
export default function App(){
 const [authStatus,setAuthStatus]=useState<"checking"|"guest"|"authenticated">("checking");
 const [user,setUser]=useState<AuthUser|null>(null);
 const [authError,setAuthError]=useState("");
 const [page,setPage]=useState<Page>("portal");
 const [selectedLiveId,setSelectedLiveId]=useState<string|null>(null);
 const [collateralReturnPage,setCollateralReturnPage]=useState<Page>("files");
 const [liveReturnPage,setLiveReturnPage]=useState<Page>("files");
 const [selectedAuditId,setSelectedAuditId]=useState<string|null>(null);
 const [liveRefresh,setLiveRefresh]=useState(0);
 const [submissionMessage,setSubmissionMessage]=useState("");
 useEffect(()=>{let active=true;getCurrentUser().then(u=>{if(!active)return;setUser(u);setAuthStatus(u?"authenticated":"guest");}).catch(e=>{if(active){setAuthError(e instanceof Error?e.message:"Unable to verify your backend profile.");setAuthStatus("guest");}});return ()=>{active=false;};},[]);
 const handleLogin=(u:AuthUser)=>{setAuthError("");setSubmissionMessage("");setLiveRefresh(0);setUser(u);setPage("portal");setSelectedLiveId(null);setSelectedAuditId(null);setAuthStatus("authenticated");};
 const handleLogout=async()=>{try{await logoutRequest();}catch(e){console.error("Logout failed",e);return;}setSubmissionMessage("");setLiveRefresh(0);setUser(null);setAuthStatus("guest");setPage("portal");setSelectedAuditId(null);};
 const navigate=(next:Page)=>{
  if(user?.role==="borrower"&&!["portal","files","live-detail","about","system-status","new-application"].includes(next))return;
  if(user?.role!=="underwriter"&&(next==="audit"||next==="stress"||next==="settlement"))return;
  setPage(next);window.scrollTo(0,0);
 };
 const onSubmitted=(id:string)=>{setSubmissionMessage(`Application ${id} created in Firestore.`);setLiveRefresh(v=>v+1);navigate("files");};
 const openLive=(id:string)=>{setSelectedLiveId(id);setLiveReturnPage(page==="portal"||page==="pipeline"||page==="files"||page==="audit"?page:"files");navigate("live-detail");};
 const openCollateral=(id:string)=>{if(user?.role==="borrower")return;setSelectedLiveId(id);setCollateralReturnPage(page==="pipeline"||page==="portal"||page==="files"?page:"files");navigate("collateral");};
 const openAudit=(id:string)=>{if(user?.role!=="underwriter")return;setSelectedAuditId(id);navigate("audit");};
 if(authStatus==="checking")return <div className="auth-shell"><div className="auth-card panel" role="status">Checking login session…</div></div>;
 if(authStatus==="guest"||!user)return <Login onLogin={handleLogin} initialError={authError}/>;
 return <div className="layout"><Sidebar page={page} role={user.role} onNavigate={navigate}/><main className="main"><Header title={labels[page]} username={user.username} role={user.role} onLogout={handleLogout}/><div className="content">
 {page==="system-status"&&<><h1 className="page-title">AL-Core connection status</h1><p className="subtitle">Firebase authentication, backend profile and verified role access.</p><BackendStatus key={user.uid} user={user}/></>}
 {submissionMessage&&(page==="portal"||page==="files")&&<div className="notice" role="status">{submissionMessage}</div>}
 {(page==="portal"||page==="files")&&<LiveApplications key={`${user.uid}-${liveRefresh}`} user={user} onOpenApplication={openLive} onOpenCollateral={user.role==="borrower"?undefined:openCollateral} dashboard={page==="portal"}/>}
 {page==="pipeline"&&user.role!=="borrower"&&<LoanPipeline key={user.uid} user={user} onOpenFile={openLive}/>}
 {page==="collateral"&&selectedLiveId&&user.role!=="borrower"&&<CollateralAssessment key={`${user.uid}-${selectedLiveId}`} applicationId={selectedLiveId} role={user.role} onBack={()=>navigate(collateralReturnPage)} onOpenLive={()=>openLive(selectedLiveId)}/>}
 {page==="live-detail"&&selectedLiveId&&<LiveApplicationDetail key={`${user.uid}-${selectedLiveId}`} applicationId={selectedLiveId} role={user.role} onBack={()=>navigate(liveReturnPage)} onOpenAudit={user.role==="underwriter"?()=>openAudit(selectedLiveId):undefined}/>}
 {page==="new-application"&&user.role==="borrower"&&<NewMortgageApplication onSaved={onSubmitted} onCancel={()=>navigate("files")}/>}
 {page==="audit"&&user.role==="underwriter"&&<AIAuditConsole key={user.uid} selectedId={selectedAuditId} onSelect={setSelectedAuditId} onViewFile={openLive}/>}
 {page==="stress"&&user.role==="underwriter"&&<StressTesting/>}
 {page==="settlement"&&user.role==="underwriter"&&<DecisionExports/>}
 {user.role==="underwriter"&&features.includes(page as PortalFeature)&&<PortalPlaceholder feature={page as PortalFeature} role={user.role} onBack={()=>navigate("portal")}/>}
 {page==="messages"&&user.role!=="borrower"&&<StaffMessages key={user.uid} role={user.role}/>}
 {page==="about"&&<About/>}
 <footer className="foot"><span>AL-Web | Agentic Lender</span><span>AL-Core live records · Development prototype</span></footer>
 </div></main></div>;
}
