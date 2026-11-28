"""
Mortgage messaging service.

Provides private application-related conversations between:
- A borrower and their assigned broker.
- A borrower and the underwriter who made the final decision.

Application visibility does not grant access to private conversations.
"""

import hashlib
import json

from datetime import datetime, timezone

from fastapi import HTTPException
from google.cloud import firestore
from google.cloud.firestore_v1 import FieldFilter
from google.api_core.exceptions import AlreadyExists

from app.firebase import db
from app.applications import get_application
from app.users import get_user_profile

from app.models import (
    ApplicationStatus,
    ApplicationContactsResponse,
    ContactResponse,
    ConversationType,
    ConversationResponse,
    ConversationListResponse,
    LoanApplicationResponse,
    MessageResponse,
    MessageListResponse,
    UnderwriterDecision,
    UserProfile,
    UserRole,
)


def get_required_application(
    application_id: str,
) -> LoanApplicationResponse:
    """Retrieve an application or raise a 404 response."""

    application = get_application(application_id)

    if application is None:
        raise HTTPException(
            status_code=404,
            detail="Application not found",
        )

    return application


def has_final_underwriter_decision(
    application: LoanApplicationResponse,
) -> bool:
    """Check whether a formal human underwriting decision exists."""

    return (
        bool(application.decidedBy)
        and application.decidedAt is not None
        and application.underwriterDecision in (
            UnderwriterDecision.APPROVED,
            UnderwriterDecision.REJECTED,
        )
        and application.lifecycleStatus in (
            ApplicationStatus.UNDERWRITER_APPROVED,
            ApplicationStatus.FUNDED,
            ApplicationStatus.CLOSED,
        )
    )


def resolve_conversation_participants(
    application: LoanApplicationResponse,
    conversation_type: ConversationType,
) -> list[str]:
    """
    Determine the permitted participants from trusted application data.

    Underwriter messaging is enabled only after a formal human decision.
    """

    if conversation_type == ConversationType.BROKER:
        staff_id = application.brokerId

        if not staff_id:
            raise HTTPException(
                status_code=409,
                detail="No broker is assigned to this application",
            )

    elif conversation_type == ConversationType.UNDERWRITER:
        if not has_final_underwriter_decision(application):
            raise HTTPException(
                status_code=409,
                detail="Underwriter messaging is not yet available",
            )

        staff_id = application.decidedBy

    else:
        raise HTTPException(
            status_code=400,
            detail="Invalid conversation type",
        )

    # Prevent malformed application records from producing self-conversations.
    if staff_id == application.borrowerId:
        raise HTTPException(
            status_code=409,
            detail="Invalid conversation participants",
        )

    return [
        application.borrowerId,
        staff_id,
    ]


def require_application_messaging_access(
    application: LoanApplicationResponse,
    profile: UserProfile,
) -> None:
    """
    Verify that a user is eligible for application-related messaging.

    Unlike normal application retrieval, an underwriter must have made
    the application's final decision to participate in messaging.
    """

    if (
        profile.role == UserRole.BORROWER
        and profile.uid == application.borrowerId
    ):
        return

    if (
        profile.role == UserRole.BROKER
        and profile.uid == application.brokerId
    ):
        return

    if (
        profile.role == UserRole.UNDERWRITER
        and has_final_underwriter_decision(application)
        and profile.uid == application.decidedBy
    ):
        return

    raise HTTPException(
        status_code=403,
        detail="Insufficient messaging permissions",
    )


def require_participant_access(
    application: LoanApplicationResponse,
    conversation_type: ConversationType,
    profile: UserProfile,
) -> list[str]:
    """Verify access to a specific broker or underwriter conversation."""

    require_application_messaging_access(application, profile)

    participant_ids = resolve_conversation_participants(
        application,
        conversation_type,
    )

    if profile.uid not in participant_ids:
        raise HTTPException(
            status_code=403,
            detail="Insufficient messaging permissions",
        )

    # Confirm that the authenticated user's role matches their position
    # within the conversation, not just their stored UID.
    expected_role = (
        UserRole.BORROWER
        if profile.uid == application.borrowerId
        else (
            UserRole.BROKER
            if conversation_type == ConversationType.BROKER
            else UserRole.UNDERWRITER
        )
    )

    if profile.role != expected_role:
        raise HTTPException(
            status_code=403,
            detail="Insufficient messaging permissions",
        )

    return participant_ids


def build_contact(
    uid: str,
    expected_role: UserRole,
    conversation_type: ConversationType,
) -> ContactResponse | None:
    """Retrieve safe contact information for an eligible participant."""

    profile = get_user_profile(uid)

    # Ignore missing profiles or users whose role is no longer valid.
    if profile is None or profile.role != expected_role:
        return None

    display_name = (
        profile.display_name.strip()
        or f"{profile.first_name} {profile.last_name}".strip()
        or expected_role.value.capitalize()
    )

    return ContactResponse(
        uid=profile.uid,
        displayName=display_name,
        role=profile.role,
        conversationType=conversation_type,
    )


def get_application_contacts(
    application_id: str,
    profile: UserProfile,
) -> ApplicationContactsResponse:
    """
    Retrieve the contacts available to an authenticated user.

    Borrowers can contact their assigned broker and, following a human
    decision, the deciding underwriter. Staff can contact the borrower.
    """

    application = get_required_application(application_id)

    require_application_messaging_access(application, profile)

    contacts = []

    if profile.role == UserRole.BORROWER:

        if application.brokerId:
            contact = build_contact(
                application.brokerId,
                UserRole.BROKER,
                ConversationType.BROKER,
            )

            if contact is not None:
                contacts.append(contact)

        if has_final_underwriter_decision(application):
            contact = build_contact(
                application.decidedBy,
                UserRole.UNDERWRITER,
                ConversationType.UNDERWRITER,
            )

            if contact is not None:
                contacts.append(contact)

    elif profile.role == UserRole.BROKER:

        contact = build_contact(
            application.borrowerId,
            UserRole.BORROWER,
            ConversationType.BROKER,
        )

        if contact is not None:
            contacts.append(contact)

    elif profile.role == UserRole.UNDERWRITER:

        contact = build_contact(
            application.borrowerId,
            UserRole.BORROWER,
            ConversationType.UNDERWRITER,
        )

        if contact is not None:
            contacts.append(contact)

    return ApplicationContactsResponse(
        applicationId=application_id,
        contacts=contacts,
    )


def generate_conversation_id(
    application_id: str,
    conversation_type: ConversationType,
    participant_ids: list[str],
) -> str:
    """
    Generate a deterministic ID for a conversation.

    Both participants obtain the same conversation ID, preventing
    duplicate conversations when creation requests are repeated.
    """

    identity = json.dumps(
        [
            application_id,
            conversation_type.value,
            *sorted(participant_ids),
        ],
        separators=(",", ":"),
    )

    return hashlib.sha256(
        identity.encode("utf-8")
    ).hexdigest()


def conversation_from_snapshot(
    snapshot,
) -> ConversationResponse:
    """Convert a Firestore conversation into an API response."""

    return ConversationResponse(
        conversationId=snapshot.id,
        **snapshot.to_dict(),
    )


def create_or_get_conversation(
    application_id: str,
    conversation_type: ConversationType,
    profile: UserProfile,
) -> ConversationResponse:
    """Create a private conversation or return the existing record."""

    application = get_required_application(application_id)

    participant_ids = require_participant_access(
        application,
        conversation_type,
        profile,
    )

    # Confirm that the other participant has an existing profile
    # and still holds the appropriate role.
    borrower_id, staff_id = participant_ids

    borrower = get_user_profile(borrower_id)
    staff = get_user_profile(staff_id)

    expected_staff_role = (
        UserRole.BROKER
        if conversation_type == ConversationType.BROKER
        else UserRole.UNDERWRITER
    )

    if (
        borrower is None
        or borrower.role != UserRole.BORROWER
        or staff is None
        or staff.role != expected_staff_role
    ):
        raise HTTPException(
            status_code=409,
            detail="Conversation participant is unavailable",
        )

    conversation_id = generate_conversation_id(
        application_id,
        conversation_type,
        participant_ids,
    )

    conversation_ref = (
        db.collection("conversations")
        .document(conversation_id)
    )

    now = datetime.now(timezone.utc)

    conversation_record = {
        "applicationId": application_id,
        "conversationType": conversation_type.value,
        "participantIds": participant_ids,
        "createdAt": now,
        "updatedAt": now,
        "lastMessage": None,
        "lastMessageSenderId": None,
        "lastMessageAt": None,
    }

    try:
        # Firestore create() is atomic and fails if the document exists.
        # It cannot overwrite an existing conversation or its history.
        conversation_ref.create(conversation_record)

    except AlreadyExists:
        # An identical conversation already exists.
        pass

    return get_conversation(conversation_id, profile)


def authorize_conversation_snapshot(
    snapshot,
    profile: UserProfile,
) -> ConversationResponse:
    """
    Validate stored membership and current application relationships.

    A former broker or a non-deciding underwriter must not gain access
    simply because they can view the underlying mortgage application.
    """

    if not snapshot.exists:
        raise HTTPException(
            status_code=404,
            detail="Conversation not found",
        )

    conversation = conversation_from_snapshot(snapshot)

    # Reject unrelated users before retrieving application details.
    if profile.uid not in conversation.participantIds:
        raise HTTPException(
            status_code=403,
            detail="Insufficient messaging permissions",
        )

    application = get_required_application(
        conversation.applicationId
    )

    expected_participants = require_participant_access(
        application,
        conversation.conversationType,
        profile,
    )

    # Reject outdated conversations after participant reassignment.
    if (
        sorted(conversation.participantIds)
        != sorted(expected_participants)
    ):
        raise HTTPException(
            status_code=403,
            detail="Conversation participants are no longer valid",
        )

    return conversation


def get_conversation(
    conversation_id: str,
    profile: UserProfile,
) -> ConversationResponse:
    """Retrieve a conversation after verifying participant access."""

    snapshot = (
        db.collection("conversations")
        .document(conversation_id)
        .get()
    )

    return authorize_conversation_snapshot(
        snapshot,
        profile,
    )


def list_conversations(
    profile: UserProfile,
) -> ConversationListResponse:
    """Retrieve conversations belonging to the authenticated user."""

    documents = (
        db.collection("conversations")
        .where(
            filter=FieldFilter(
                "participantIds",
                "array_contains",
                profile.uid,
            )
        )
        .stream()
    )

    conversations = []

    for document in documents:
        try:
            conversation = authorize_conversation_snapshot(
                document,
                profile,
            )

            conversations.append(conversation)

        except HTTPException as error:
            # Hide outdated or inaccessible conversations from the inbox.
            if error.status_code in (403, 404, 409):
                continue

            raise

    # Return recently updated conversations first.
    conversations.sort(
        key=lambda conversation: conversation.updatedAt,
        reverse=True,
    )

    return ConversationListResponse(
        conversations=conversations
    )


def send_message(
    conversation_id: str,
    message: str,
    profile: UserProfile,
) -> MessageResponse:
    """Save a message and update the conversation preview atomically."""

    conversation = get_conversation(
        conversation_id,
        profile,
    )

    conversation_ref = (
        db.collection("conversations")
        .document(conversation_id)
    )

    message_ref = (
        conversation_ref.collection("messages")
        .document()
    )

    application_ref = (
        db.collection("applications")
        .document(conversation.applicationId)
    )

    transaction = db.transaction()

    @firestore.transactional
    def save_message(transaction):
        # Recheck conversation membership and application relationships
        # inside the transaction before performing any writes.
        conversation_snapshot = conversation_ref.get(
            transaction=transaction
        )

        application_snapshot = application_ref.get(
            transaction=transaction
        )

        if not conversation_snapshot.exists:
            raise HTTPException(
                status_code=404,
                detail="Conversation not found",
            )

        if not application_snapshot.exists:
            raise HTTPException(
                status_code=404,
                detail="Application not found",
            )

        current_conversation = conversation_from_snapshot(
            conversation_snapshot
        )

        application = LoanApplicationResponse(
            applicationId=application_snapshot.id,
            **application_snapshot.to_dict(),
        )

        if current_conversation.applicationId != application.applicationId:
            raise HTTPException(
                status_code=409,
                detail="Conversation application has changed",
            )

        participant_ids = require_participant_access(
            application,
            current_conversation.conversationType,
            profile,
        )

        if (
            sorted(current_conversation.participantIds)
            != sorted(participant_ids)
        ):
            raise HTTPException(
                status_code=403,
                detail="Conversation participants are no longer valid",
            )

        now = datetime.now(timezone.utc)

        message_record = {
            "senderId": profile.uid,
            "message": message,
            "createdAt": now,
        }

        # Commit the message and inbox preview together so that
        # one cannot be saved successfully without the other.
        transaction.create(
            message_ref,
            message_record,
        )

        transaction.update(
            conversation_ref,
            {
                "lastMessage": message,
                "lastMessageSenderId": profile.uid,
                "lastMessageAt": now,
                "updatedAt": now,
            },
        )

        return MessageResponse(
            messageId=message_ref.id,
            conversationId=conversation_id,
            **message_record,
        )

    return save_message(transaction)


def get_messages(
    conversation_id: str,
    profile: UserProfile,
    limit: int = 30,
    cursor: str | None = None,
) -> MessageListResponse:
    """
    Retrieve messages in reverse chronological order.

    The cursor is the ID of the last message returned by the
    previous page, allowing clients to load older messages.
    """

    get_conversation(
        conversation_id,
        profile,
    )

    messages_ref = (
        db.collection("conversations")
        .document(conversation_id)
        .collection("messages")
    )

    # Use the document ID as a secondary ordering field to maintain
    # stable pagination when messages share the same timestamp.
    query = (
        messages_ref
        .order_by(
            "createdAt",
            direction=firestore.Query.DESCENDING,
        )
        .order_by(
            "__name__",
            direction=firestore.Query.DESCENDING,
        )
    )

    if cursor is not None:

        # A cursor must identify a message in this conversation.
        if not cursor or "/" in cursor:
            raise HTTPException(
                status_code=400,
                detail="Invalid message cursor",
            )

        cursor_snapshot = messages_ref.document(cursor).get()

        if not cursor_snapshot.exists:
            raise HTTPException(
                status_code=400,
                detail="Invalid message cursor",
            )

        query = query.start_after(cursor_snapshot)

    # Retrieve one extra message to determine whether another page exists.
    documents = list(
        query.limit(limit + 1).stream()
    )

    has_more = len(documents) > limit
    page = documents[:limit]

    messages = [
        MessageResponse(
            messageId=document.id,
            conversationId=conversation_id,
            **document.to_dict(),
        )
        for document in page
    ]

    next_cursor = (
        page[-1].id
        if has_more and page
        else None
    )

    return MessageListResponse(
        conversationId=conversation_id,
        messages=messages,
        nextCursor=next_cursor,
    )
