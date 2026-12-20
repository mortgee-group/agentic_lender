from datetime import datetime
from enum import Enum
from typing import Literal
from pydantic import (
    BaseModel,
    Field,
    ConfigDict,
    field_validator,
    model_validator,
    SecretStr,
)
# Predefined mortgage product interest rate: 400 basis points = 4.00% APR.
MORTGAGE_APR_BASIS_POINTS = 400

class UserRole(str, Enum):
    BORROWER = "borrower"
    BROKER = "broker"
    UNDERWRITER = "underwriter"


class UserProfile(BaseModel):
    uid: str
    email: str
    role: UserRole
    display_name: str = Field(default="")
    first_name: str = Field(default="")
    last_name: str = Field(default="")
    phone_number: str | None = None
    createdAt: datetime | None = None
    updatedAt: datetime | None = None

# Borrower feedback is independent of mortgage applications.
class SupportRequestCreate(BaseModel):
    model_config = ConfigDict(extra="forbid", str_strip_whitespace=True)

    subject: str = Field(min_length=1, max_length=120)
    message: str = Field(min_length=1, max_length=2000)


class SupportRequestResponse(BaseModel):
    requestId: str
    status: Literal["SUBMITTED"]
    createdAt: datetime


class ReviewCreate(BaseModel):
    model_config = ConfigDict(extra="forbid", str_strip_whitespace=True)

    rating: int = Field(strict=True, ge=1, le=5)
    comment: str | None = Field(default=None, min_length=1, max_length=1000)


class ReviewResponse(BaseModel):
    reviewId: str
    rating: int
    createdAt: datetime


class SupportRequestDetail(SupportRequestResponse):
    subject: str
    message: str


class ReviewDetail(ReviewResponse):
    comment: str | None = None


class UserProfileCreate(BaseModel):
    first_name: str = Field(min_length=1, max_length=30)
    last_name: str = Field(min_length=1, max_length=50)
    phone_number: str | None = Field(default=None, max_length=20)

    # Borrower registration remains compatible with existing clients.
    # Staff registration requires a valid server-controlled invitation.
    role: UserRole

    invitation_code: SecretStr | None = None


class ApplicationStatus(str, Enum):
    APPLIED = "APPLIED"
    AI_DELIBERATED = "AI_DELIBERATED"
    UNDERWRITER_APPROVED = "UNDERWRITER_APPROVED"
    FUNDED = "FUNDED"
    CLOSED = "CLOSED"

class AppraisalPaymentStatus(str, Enum):
    UNPAID = "UNPAID"
    PENDING = "PENDING"
    PAID = "PAID"
    FAILED = "FAILED"


class AppraisalPaymentResponse(BaseModel):
    applicationId: str
    appraisalPaymentStatus: AppraisalPaymentStatus
    appraisalFeeAmountCents: int = Field(ge=50)
    currency: Literal["eur"] = "eur"
    appraisalPaymentId: str | None = None
    appraisalPaidAt: datetime | None = None


class AppraisalCheckoutResponse(AppraisalPaymentResponse):
    clientSecret: str | None = None
    publishableKey: str | None = None


class UnderwriterDecision(str, Enum):
    APPROVED = "APPROVED"
    REJECTED = "REJECTED"


# Shared property categories.
# Existing categories are retained for frontend compatibility.
# Additional categories align with AL-AI's property normalisation.
PropertyType = Literal[
    # Existing AL-Core categories
    "APARTMENT",
    "DETACHED",
    "SEMI_DETACHED",
    "TERRACED",
    "BUNGALOW",
    "TOWN_HOUSE",
    "COMMERCIAL",
    "OTHER",

    # Additional AL-AI categories
    "END_OF_TERRACE",
    "DUPLEX",
    "SITE",
    "UNKNOWN",
]


BERCode = Literal[
    "A1", "A2", "A3",
    "B1", "B2", "B3",
    "C1", "C2", "C3",
    "D1", "D2",
    "E1", "E2",
    "F", "G", "EXEMPT",
]


class PropertyDetails(BaseModel):
    county: str = Field(
        min_length=1,
        max_length=50,
    )

    floor_area: float = Field(
        gt=0,
        allow_inf_nan=False,
        description="Property floor area in square metres (m²)",
    )

    bedrooms: int = Field(ge=0)
    bathrooms: int = Field(ge=0)

    year_built: int = Field(
        ge=1800,
        le=2030,
    )

    property_type: PropertyType
    ber_rating: BERCode

    @field_validator("county", mode="before")
    @classmethod
    def normalize_county(cls, value):
        if isinstance(value, str):
            return value.strip().title()

        return value

    @field_validator("property_type", mode="before")
    @classmethod
    def normalize_property_type(cls, value):
        if not isinstance(value, str):
            return value

        normalized = (
            value.strip()
            .upper()
            .replace("-", "_")
            .replace(" ", "_")
        )

        aliases = {
            "FLAT": "APARTMENT",
            "END_OF_TERRACED": "END_OF_TERRACE",
        }

        return aliases.get(normalized, normalized)

    @field_validator("ber_rating", mode="before")
    @classmethod
    def normalize_ber_rating(cls, value):
        if isinstance(value, str):
            return value.strip().upper()

        return value

    @field_validator(
        "floor_area",
        "bedrooms",
        "bathrooms",
        "year_built",
        mode="before",
    )
    @classmethod
    def validate_numeric_input(cls, value):
        if isinstance(value, bool):
            raise ValueError("A numeric value is required")

        return value


# Property categories represented in the fitted AL-AI RF model.
ValuationPropertyType = Literal[
    "APARTMENT",
    "DETACHED",
    "SEMI_DETACHED",
    "TERRACED",
    "END_OF_TERRACE",
    "BUNGALOW",
    "DUPLEX",
    "SITE",
    "TOWN_HOUSE",
    "HOUSE",
    "STUDIO",
]


# BER grades represented in the fitted RF model.
# EXEMPT remains available for mortgage applications but is
# not a learned category in the property prediction model.
ValuationBERCode = Literal[
    "A1", "A2", "A3",
    "B1", "B2", "B3",
    "C1", "C2", "C3",
    "D1", "D2",
    "E1", "E2",
    "F", "G",
]


# Republic of Ireland counties represented in the RF model.
ValuationCounty = Literal[
    "Carlow",
    "Cavan",
    "Clare",
    "Cork",
    "Donegal",
    "Dublin",
    "Galway",
    "Kerry",
    "Kildare",
    "Kilkenny",
    "Laois",
    "Leitrim",
    "Limerick",
    "Longford",
    "Louth",
    "Mayo",
    "Meath",
    "Monaghan",
    "Offaly",
    "Roscommon",
    "Sligo",
    "Tipperary",
    "Waterford",
    "Westmeath",
    "Wexford",
    "Wicklow",
]


class PropertyValuationRequest(PropertyDetails):
    """
    Standalone borrower property price estimate.

    Restricts categorical inputs to values represented in the
    fitted Random Forest model and rejects unexpected fields.
    """

    model_config = ConfigDict(
        extra="forbid",
        allow_inf_nan=False,
    )

    county: ValuationCounty
    property_type: ValuationPropertyType
    ber_rating: ValuationBERCode

    @field_validator("property_type", mode="before")
    @classmethod
    def normalize_valuation_aliases(cls, value):
        """Accept equivalent RF and application category names."""

        if not isinstance(value, str):
            return value

        normalized = (
            value.strip()
            .upper()
            .replace("-", "_")
            .replace(" ", "_")
        )

        aliases = {
            "SEMI_D": "SEMI_DETACHED",
            "TERRACE": "TERRACED",
            "TOWNHOUSE": "TOWN_HOUSE",
        }

        return aliases.get(normalized, normalized)


class PropertyValuationResponse(BaseModel):
    """Random Forest property price estimate in EUR."""

    model_config = ConfigDict(
        allow_inf_nan=False,
    )

    model: Literal["rf"]

    prediction: float = Field(
        gt=0,
        strict=True,
        description="Estimated property market value in EUR",
    )

class LoanApplicationCreate(BaseModel):
    householdAnnualGrossIncome: float = Field(ge=0)
    existingDebtLiabilities: float = Field(ge=0)
    deposit: float = Field(ge=0)

    requestedMortgageTerm: int = Field(ge=1, le=40)
    sellerAskingPrice: float = Field(gt=0)

    property: PropertyDetails

    @model_validator(mode="after")
    def validate_deposit(self):
        if self.deposit >= self.sellerAskingPrice:
            raise ValueError(
                "Deposit must be less than the property asking price"
            )
        return self


class LoanApplication(LoanApplicationCreate):
    # Application identity and ownership.
    # The application ID is the Firestore document ID.
    
    borrowerId: str
    brokerId: str | None = None

    requestedLoanAmount: float | None = Field(default=None, ge=0)
    approvedLoanAmount: float | None = Field(default=None, gt=0)
    approvedAprBasisPoints: int | None = Field(default=None, ge=0)
    interestRateConfirmed: bool = False
    estimatedLTV: float | None = Field(default=None, ge=0)
    DTI: float | None = Field(default=None, ge=0)
    approvalLikelihood: Literal["High", "Medium", "Low"] | None = None
    riskTier: Literal["Tier 1", "Tier 2", "Tier 3", "Tier 4", "Tier 5"] | None = None
    # Application workflow.
    lifecycleStatus: ApplicationStatus = ApplicationStatus.APPLIED
    # Final decision made by an authorised Underwriter.
    underwriterDecision: UnderwriterDecision | None = None
    decidedBy: str | None = None
    decidedAt: datetime | None = None

    # Server-owned appraisal payment fields. Legacy applications default to unpaid.
    appraisalPaymentStatus: AppraisalPaymentStatus = AppraisalPaymentStatus.UNPAID
    appraisalFeeAmountCents: int | None = None
    appraisalPaymentId: str | None = None
    appraisalPaidAt: datetime | None = None

    # Simulated funding and post-funding closure. Optional for older records.
    fundedAmount: float | None = Field(default=None, gt=0, allow_inf_nan=False)
    fundedAt: datetime | None = None
    fundedBy: str | None = None
    fundingMode: Literal["SIMULATED"] | None = None
    closedAt: datetime | None = None
    closedBy: str | None = None
    closureReason: Literal["SIMULATED_SETTLEMENT"] | None = None

    # References to persisted lending evidence.
    # Optional for compatibility with historical applications.
    aiDecisionId: str | None = None
    valuationId: str | None = None

    # Firestore timestamps.
    createdAt: datetime
    updatedAt: datetime
    submittedAt: datetime | None = None


class LoanApplicationResponse(LoanApplication):
    applicationId: str


class CollateralAssessmentResponse(BaseModel):
    applicationId: str
    valuationId: str
    assessedAt: datetime | None = None
    predicted_value: float | None = None
    overvaluation_pct: float | None = None
    ltv: float | None = None
    dti: float | None = None
    stress_tested_repayment: float | None = None
    max_borrowing_capacity: float | None = None
    ecb_benchmark_rate: float | None = None
    stress_test_rate: float | None = None


class FundingResponse(BaseModel):
    applicationId: str
    lifecycleStatus: Literal["FUNDED"]
    fundedAmount: float = Field(gt=0, allow_inf_nan=False)
    fundedAt: datetime
    fundedBy: str
    fundingMode: Literal["SIMULATED"]
    updatedAt: datetime


class ClosureResponse(BaseModel):
    applicationId: str
    lifecycleStatus: Literal["CLOSED"]
    closedAt: datetime
    closedBy: str
    closureReason: Literal["SIMULATED_SETTLEMENT"]
    updatedAt: datetime


class UnderwriterDecisionRequest(BaseModel):
    decision: UnderwriterDecision
    confirmInterestRate: bool = False

    @model_validator(mode="after")
    def validate_interest_rate_confirmation(self):
        if (
            self.decision == UnderwriterDecision.APPROVED
            and not self.confirmInterestRate
        ):
            raise ValueError(
                "Interest rate confirmation is required for approval"
            )

        return self


class TokenizationStatus(str, Enum):
    """Tracks the blockchain tokenization state of an approved mortgage."""

    PENDING = "PENDING"
    COMPLETED = "COMPLETED"


class TokenizationResponse(BaseModel):
    """Blockchain tokenization details for an authorised application."""

    applicationId: str
    status: TokenizationStatus

    tokenId: int | None = Field(default=None, ge=0)
    transactionHash: str | None = None
    contractAddress: str | None = None
    chainId: int | None = Field(default=None, gt=0)
    auditHash: str | None = None

    createdAt: datetime | None = None
    completedAt: datetime | None = None


class ConversationType(str, Enum):
    """Identifies the staff member involved in a mortgage conversation."""

    BROKER = "BROKER"
    UNDERWRITER = "UNDERWRITER"


class ContactResponse(BaseModel):
    """A user available for application-related messaging."""

    uid: str
    displayName: str
    role: UserRole
    conversationType: ConversationType


class ApplicationContactsResponse(BaseModel):
    """Available messaging contacts for a mortgage application."""

    applicationId: str
    contacts: list[ContactResponse] = Field(default_factory=list)


class ConversationCreate(BaseModel):
    """
    Request to start a conversation.

    AL-Core determines the participants from the mortgage application.
    Clients cannot supply arbitrary participant IDs.
    """

    model_config = ConfigDict(extra="forbid")

    conversationType: ConversationType


class ConversationResponse(BaseModel):
    """Metadata returned to authorised conversation participants."""

    conversationId: str
    applicationId: str
    conversationType: ConversationType
    participantIds: list[str]

    createdAt: datetime
    updatedAt: datetime

    # Store a preview to avoid retrieving every message for the inbox.
    lastMessage: str | None = None
    lastMessageSenderId: str | None = None
    lastMessageAt: datetime | None = None


class ConversationListResponse(BaseModel):
    """Conversations accessible to the authenticated user."""

    conversations: list[ConversationResponse] = Field(
        default_factory=list
    )


class MessageCreate(BaseModel):
    """
    Request to send a message.

    Sender identity and timestamps are assigned by AL-Core.
    """

    model_config = ConfigDict(extra="forbid")

    message: str = Field(min_length=1, max_length=2000)

    @field_validator("message")
    @classmethod
    def validate_message(cls, value: str) -> str:
        """Reject messages containing only whitespace."""

        value = value.strip()

        if not value:
            raise ValueError("Message cannot be empty")

        return value


class MessageResponse(BaseModel):
    """A persisted conversation message."""

    messageId: str
    conversationId: str
    senderId: str
    message: str
    createdAt: datetime


class MessageListResponse(BaseModel):
    """A paginated page of conversation messages."""

    conversationId: str

    messages: list[MessageResponse] = Field(
        default_factory=list
    )

    # Cursor identifying the starting point for the next page.
    nextCursor: str | None = None


class AuditVerificationStatus(str, Enum):
    """Represents the outcome of a mortgage audit verification."""

    VERIFIED = "VERIFIED"
    MISMATCH = "MISMATCH"
    NOT_TOKENIZED = "NOT_TOKENIZED"
    PENDING = "PENDING"
    UNAVAILABLE = "UNAVAILABLE"


class AuditVerificationChecks(BaseModel):
    """
    Individual integrity checks performed during audit verification.

    None indicates that a check could not be performed.
    False indicates that a completed check detected a mismatch.
    """

    # Compare the recomputed evidence hash with persisted hashes.
    recomputedHashMatchesStored: bool | None = None
    recomputedHashMatchesOnChain: bool | None = None
    storedHashMatchesOnChain: bool | None = None

    # Verify the blockchain network, contract and application identity.
    chainIdMatches: bool | None = None
    contractAddressMatches: bool | None = None
    applicationTokenMatches: bool | None = None

    # Verify the original mortgage tokenization transaction.
    transactionReceiptMatches: bool | None = None
    eventAuditHashMatches: bool | None = None

    # Verify the individual mortgage terms stored on-chain.
    principalMatches: bool | None = None
    aprMatches: bool | None = None
    termMatches: bool | None = None
    borrowerIdentifierMatches: bool | None = None


class AuditVerificationResponse(BaseModel):
    """
    Read-only verification result for a mortgage audit record.

    Exposes integrity results without returning the underlying
    private credit memorandum or valuation evidence.
    """

    applicationId: str
    status: AuditVerificationStatus

    # Blockchain identity associated with the tokenization record.
    tokenId: int | None = Field(default=None, ge=0)
    transactionHash: str | None = None
    contractAddress: str | None = None
    chainId: int | None = Field(default=None, gt=0)

    # Blockchain transaction metadata for audit traceability.
    transactionBlockNumber: int | None = Field(
        default=None,
        ge=0,
    )
    verificationBlockNumber: int | None = Field(
        default=None,
        ge=0,
    )

    # Compare the evidence hash against the persisted audit hashes.
    recomputedAuditHash: str | None = None
    storedAuditHash: str | None = None
    onChainAuditHash: str | None = None
    eventAuditHash: str | None = None

    # Individual verification results provide audit transparency.
    checks: AuditVerificationChecks = Field(
        default_factory=AuditVerificationChecks
    )

    detail: str | None = None

    # Time at which the verification attempt was completed.
    verifiedAt: datetime
