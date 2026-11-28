"""
Messaging API endpoints.

Exposes application contacts, private conversations and paginated
message history to authenticated AL-Mobile and AL-Web users.
"""

from typing import Annotated

from fastapi import APIRouter, Depends, Query

from app.permissions import require_role

from app.models import (
    ApplicationContactsResponse,
    ConversationCreate,
    ConversationResponse,
    ConversationListResponse,
    MessageCreate,
    MessageResponse,
    MessageListResponse,
    UserProfile,
    UserRole,
)

from app.messaging import (
    get_application_contacts,
    create_or_get_conversation,
    get_conversation,
    list_conversations,
    send_message,
    get_messages,
)


router = APIRouter(
    tags=["Messaging"]
)


# Require a valid Firebase identity and registered user profile.
# Conversation-specific permissions are enforced by the service.
MessagingUser = Annotated[
    UserProfile,
    Depends(
        require_role(
            UserRole.BORROWER,
            UserRole.BROKER,
            UserRole.UNDERWRITER,
        )
    ),
]


@router.get(
    "/applications/{application_id}/contacts",
    response_model=ApplicationContactsResponse,
)
def retrieve_application_contacts(
    application_id: str,
    profile: MessagingUser,
):
    """Retrieve the messaging contacts available for an application."""

    return get_application_contacts(
        application_id,
        profile,
    )


@router.post(
    "/applications/{application_id}/conversations",
    response_model=ConversationResponse,
)
def start_conversation(
    application_id: str,
    data: ConversationCreate,
    profile: MessagingUser,
):
    """Create a conversation or return the existing conversation."""

    return create_or_get_conversation(
        application_id,
        data.conversationType,
        profile,
    )


@router.get(
    "/conversations",
    response_model=ConversationListResponse,
)
def retrieve_conversations(
    profile: MessagingUser,
):
    """Retrieve the authenticated user's conversations."""

    return list_conversations(profile)


@router.get(
    "/conversations/{conversation_id}",
    response_model=ConversationResponse,
)
def retrieve_conversation(
    conversation_id: str,
    profile: MessagingUser,
):
    """Retrieve an authorised private conversation."""

    return get_conversation(
        conversation_id,
        profile,
    )


@router.post(
    "/conversations/{conversation_id}/messages",
    response_model=MessageResponse,
    status_code=201,
)
def submit_message(
    conversation_id: str,
    data: MessageCreate,
    profile: MessagingUser,
):
    """Send a message as the authenticated conversation participant."""

    return send_message(
        conversation_id,
        data.message,
        profile,
    )


@router.get(
    "/conversations/{conversation_id}/messages",
    response_model=MessageListResponse,
)
def retrieve_messages(
    conversation_id: str,
    profile: MessagingUser,
    limit: Annotated[int, Query(ge=1, le=100)] = 30,
    cursor: Annotated[str | None, Query(max_length=1500)] = None,
):
    """Retrieve a page of messages belonging to a conversation."""

    return get_messages(
        conversation_id,
        profile,
        limit,
        cursor,
    )
