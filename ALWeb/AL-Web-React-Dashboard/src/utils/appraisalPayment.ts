export type AppraisalPaymentStatus="UNPAID"|"PENDING"|"PAID"|"FAILED";
export type AppraisalPayment={
 applicationId:string;appraisalPaymentStatus:AppraisalPaymentStatus;appraisalFeeAmountCents:number;currency:"eur";
 appraisalPaymentId:string|null;appraisalPaidAt:string|null;
};
export function parseAppraisalPayment(value:unknown,applicationId:string):AppraisalPayment {
 if(!value||typeof value!=="object")throw new Error("Missing appraisal payment status.");
 const p=value as Record<string,unknown>;
 const status=p.appraisalPaymentStatus;
 if(p.applicationId!==applicationId||(status!=="UNPAID"&&status!=="PENDING"&&status!=="PAID"&&status!=="FAILED")||
    typeof p.appraisalFeeAmountCents!=="number"||!Number.isSafeInteger(p.appraisalFeeAmountCents)||p.appraisalFeeAmountCents<50||p.currency!=="eur")
  throw new Error("Invalid or mismatched appraisal payment response.");
 const id=typeof p.appraisalPaymentId==="string"?p.appraisalPaymentId:null;
 const at=typeof p.appraisalPaidAt==="string"&&Number.isFinite(Date.parse(p.appraisalPaidAt))?p.appraisalPaidAt:null;
 if(status==="PAID"&&(!id||!/^pi_[A-Za-z0-9_]+$/.test(id)||!at))throw new Error("AL-Core returned incomplete paid appraisal evidence.");
 return {applicationId,appraisalPaymentStatus:status,appraisalFeeAmountCents:p.appraisalFeeAmountCents,currency:"eur",appraisalPaymentId:id,appraisalPaidAt:at};
}
export function canRunAssessment(role:string,lifecycle:string,payment:AppraisalPayment|null,applicationId:string,ready:boolean):boolean{
 return ready&&role==="broker"&&lifecycle==="APPLIED"&&payment?.applicationId===applicationId&&payment.appraisalPaymentStatus==="PAID";
}
export const appraisalStatusText:Record<AppraisalPaymentStatus,string>={
 UNPAID:"Awaiting appraisal fee payment",PENDING:"Payment awaiting confirmation",FAILED:"Payment failed — borrower must resolve in the mobile app",PAID:"Payment verified by AL-Core",
};
