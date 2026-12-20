"""
Messaging API endpoints.

Exposes application contacts, private conversations and paginated
message history to authenticated AL-Mobile and AL-Web users.
"""

from typing import Annotated

from fastapi import APIRouter, Depends, Query

from app.api_docs import documented_errors, request_examples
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
    summary='List eligible application contacts',
    description=(
        '**Access:** borrower or eligible staff. Borrowers see their assigned broker and, after a '
        'human decision, the deciding underwriter. Eligible staff see the borrower.'
    ),
    responses=documented_errors(401, 403, 404, 409),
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
    summary='Open or resume conversation',
    description=(
        '**Access:** eligible borrower or staff participant. Select BROKER or UNDERWRITER; server '
        'derives both participant identities. Repeated creation returns the existing '
        'conversation.'
    ),
    responses=documented_errors(401, 403, 404, 409),
    openapi_extra=request_examples(
        {
            'broker': {'summary': 'Assigned broker', 'value': {'conversationType': 'BROKER'}},
            'underwriter': {
                'summary': 'Deciding underwriter',
                'value': {'conversationType': 'UNDERWRITER'},
            },
        },
    ),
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
    summary='List my conversations',
    description=(
        '**Access:** authenticated registered user. Returns accessible conversations and last- '
        'message previews.'
    ),
    responses=documented_errors(401, 403),
)
def retrieve_conversations(
    profile: MessagingUser,
):
    """Retrieve the authenticated user's conversations."""

    return list_conversations(profile)


@router.get(
    "/conversations/{conversation_id}",
    response_model=ConversationResponse,
    summary='Read conversation',
    description=(
        '**Access:** eligible conversation participant only. Returns participants, application '
        'reference and message preview.'
    ),
    responses=documented_errors(401, 403, 404, 409),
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
    summary='Send message',
    description=(
        '**Access:** eligible conversation participant only. Send up to 2,000 characters. Sender '
        'UID and timestamp are assigned server-side; repeated submissions may create duplicate '
        'messages.'
    ),
    responses=documented_errors(401, 403, 404, 409),
    openapi_extra=request_examples(
        {
            'message': {
                'summary': 'Synthetic message',
                'value': {'message': 'Could you provide an update on my application?'},
            },
        },
    ),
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
    summary='Read message history',
    description=(
        '**Access:** eligible conversation participant only. Returns newest messages first. Pass '
        'nextCursor as cursor to retrieve older messages; limit is 1–100.'
    ),
    responses=documented_errors(
        400,
        401,
        403,
        404,
        409,
        descriptions={400: 'Invalid message pagination cursor.'},
    ),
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
