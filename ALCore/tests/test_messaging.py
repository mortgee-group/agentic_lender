"""
Tests for mortgage messaging, participant authorisation,
conversation persistence and message retrieval.
"""

from datetime import datetime, timezone
from types import SimpleNamespace
from unittest.mock import MagicMock, patch

import pytest

from fastapi import HTTPException
from fastapi.testclient import TestClient
from google.api_core.exceptions import AlreadyExists

from app.main import app
from app.auth import verify_firebase_token

from app.models import (
    ApplicationStatus,
    ConversationType,
    ConversationResponse,
    UnderwriterDecision,
    UserProfile,
    UserRole,
)

from app.messaging import (
    has_final_underwriter_decision,
    generate_conversation_id,
    require_participant_access,
    authorize_conversation_snapshot,
    create_or_get_conversation,
    list_conversations,
    send_message,
    get_messages,
)


client = TestClient(app)

APPLICATION_ID = "APP-001"
CONVERSATION_ID = "CONV-001"

CONTACTS_ENDPOINT = (
    f"/applications/{APPLICATION_ID}/contacts"
)

CREATE_CONVERSATION_ENDPOINT = (
    f"/applications/{APPLICATION_ID}/conversations"
)

CONVERSATION_ENDPOINT = (
    f"/conversations/{CONVERSATION_ID}"
)

MESSAGES_ENDPOINT = (
    f"/conversations/{CONVERSATION_ID}/messages"
)


# ---------------------------------------------------------
# Test fixtures
# ---------------------------------------------------------


@pytest.fixture
def profiles():
    """Create authenticated identities for each supported role."""

    return {
        "borrower-001": UserProfile(
            uid="borrower-001",
            email="borrower@example.com",
            role=UserRole.BORROWER,
            display_name="Test Borrower",
        ),
        "broker-001": UserProfile(
            uid="broker-001",
            email="broker@example.com",
            role=UserRole.BROKER,
            display_name="Assigned Broker",
        ),
        "underwriter-001": UserProfile(
            uid="underwriter-001",
            email="underwriter@example.com",
            role=UserRole.UNDERWRITER,
            display_name="Deciding Underwriter",
        ),
        "borrower-002": UserProfile(
            uid="borrower-002",
            email="borrower2@example.com",
            role=UserRole.BORROWER,
            display_name="Unrelated Borrower",
        ),
        "broker-002": UserProfile(
            uid="broker-002",
            email="broker2@example.com",
            role=UserRole.BROKER,
            display_name="Unassigned Broker",
        ),
        "underwriter-002": UserProfile(
            uid="underwriter-002",
            email="underwriter2@example.com",
            role=UserRole.UNDERWRITER,
            display_name="Other Underwriter",
        ),
    }


@pytest.fixture
def pending_application():
    """An application without a final human underwriting decision."""

    return SimpleNamespace(
        applicationId=APPLICATION_ID,
        borrowerId="borrower-001",
        brokerId="broker-001",
        lifecycleStatus=ApplicationStatus.APPLIED,
        underwriterDecision=None,
        decidedBy=None,
        decidedAt=None,
    )


@pytest.fixture
def approved_application(pending_application):
    """An application approved by the deciding underwriter."""

    pending_application.lifecycleStatus = (
        ApplicationStatus.UNDERWRITER_APPROVED
    )

    pending_application.underwriterDecision = (
        UnderwriterDecision.APPROVED
    )

    pending_application.decidedBy = "underwriter-001"
    pending_application.decidedAt = datetime.now(timezone.utc)

    return pending_application


@pytest.fixture
def rejected_application(pending_application):
    """A rejected application with a recorded human decision."""

    pending_application.lifecycleStatus = (
        ApplicationStatus.CLOSED
    )

    pending_application.underwriterDecision = (
        UnderwriterDecision.REJECTED
    )

    pending_application.decidedBy = "underwriter-001"
    pending_application.decidedAt = datetime.now(timezone.utc)

    return pending_application


@pytest.fixture
def authenticate(profiles):
    """
    Mock Firebase authentication while preserving the actual
    require_role dependency and messaging access checks.
    """

    original_overrides = app.dependency_overrides.copy()
    app.dependency_overrides.clear()

    def authenticate_user(uid):
        app.dependency_overrides[verify_firebase_token] = (
            lambda: {"uid": uid}
        )

        return patch(
            "app.permissions.get_user_profile",
            return_value=profiles[uid],
        )

    yield authenticate_user

    # Restore existing overrides to prevent cross-test interference.
    app.dependency_overrides.clear()
    app.dependency_overrides.update(original_overrides)


@pytest.fixture
def broker_conversation():
    """A stored conversation between borrower and assigned broker."""

    now = datetime.now(timezone.utc)

    return ConversationResponse(
        conversationId=CONVERSATION_ID,
        applicationId=APPLICATION_ID,
        conversationType=ConversationType.BROKER,
        participantIds=[
            "borrower-001",
            "broker-001",
        ],
        createdAt=now,
        updatedAt=now,
    )


@pytest.fixture
def underwriter_conversation(broker_conversation):
    """A private borrower-to-underwriter conversation."""

    return broker_conversation.model_copy(
        update={
            "conversationType": ConversationType.UNDERWRITER,
            "participantIds": [
                "borrower-001",
                "underwriter-001",
            ],
        }
    )


def make_snapshot(conversation):
    """Create a mock Firestore document from conversation metadata."""

    snapshot = MagicMock()

    snapshot.exists = True
    snapshot.id = conversation.conversationId

    snapshot.to_dict.return_value = conversation.model_dump(
        mode="python",
        exclude={"conversationId"},
    )

    return snapshot


def make_message_snapshot(message_id, sender_id, message, created_at):
    """Create a mock Firestore message document."""

    snapshot = MagicMock()

    snapshot.id = message_id
    snapshot.exists = True

    snapshot.to_dict.return_value = {
        "senderId": sender_id,
        "message": message,
        "createdAt": created_at,
    }

    return snapshot


# ---------------------------------------------------------
# Contact retrieval tests
# ---------------------------------------------------------


def test_borrower_can_contact_broker_before_decision(
    authenticate,
    profiles,
    pending_application,
):
    with (
        authenticate("borrower-001"),
        patch(
            "app.messaging.get_application",
            return_value=pending_application,
        ),
        patch(
            "app.messaging.get_user_profile",
            side_effect=profiles.get,
        ),
    ):
        response = client.get(CONTACTS_ENDPOINT)

    assert response.status_code == 200

    contacts = response.json()["contacts"]

    assert len(contacts) == 1
    assert contacts[0]["uid"] == "broker-001"
    assert contacts[0]["role"] == "broker"
    assert contacts[0]["conversationType"] == "BROKER"

    # Contact responses must not expose private profile details.
    assert "email" not in contacts[0]
    assert "phone_number" not in contacts[0]


def test_borrower_can_contact_broker_and_underwriter_after_approval(
    authenticate,
    profiles,
    approved_application,
):
    with (
        authenticate("borrower-001"),
        patch(
            "app.messaging.get_application",
            return_value=approved_application,
        ),
        patch(
            "app.messaging.get_user_profile",
            side_effect=profiles.get,
        ),
    ):
        response = client.get(CONTACTS_ENDPOINT)

    assert response.status_code == 200

    contacts = response.json()["contacts"]

    assert len(contacts) == 2

    assert {contact["uid"] for contact in contacts} == {
        "broker-001",
        "underwriter-001",
    }


def test_rejected_borrower_can_contact_deciding_underwriter(
    authenticate,
    profiles,
    rejected_application,
):
    with (
        authenticate("borrower-001"),
        patch(
            "app.messaging.get_application",
            return_value=rejected_application,
        ),
        patch(
            "app.messaging.get_user_profile",
            side_effect=profiles.get,
        ),
    ):
        response = client.get(CONTACTS_ENDPOINT)

    assert response.status_code == 200

    contacts = response.json()["contacts"]

    assert any(
        contact["uid"] == "underwriter-001"
        for contact in contacts
    )


@pytest.mark.parametrize(
    "uid,expected_type",
    [
        ("broker-001", "BROKER"),
        ("underwriter-001", "UNDERWRITER"),
    ],
)
def test_authorised_staff_can_contact_borrower(
    uid,
    expected_type,
    authenticate,
    profiles,
    approved_application,
):
    with (
        authenticate(uid),
        patch(
            "app.messaging.get_application",
            return_value=approved_application,
        ),
        patch(
            "app.messaging.get_user_profile",
            side_effect=profiles.get,
        ),
    ):
        response = client.get(CONTACTS_ENDPOINT)

    assert response.status_code == 200

    contacts = response.json()["contacts"]

    assert len(contacts) == 1
    assert contacts[0]["uid"] == "borrower-001"
    assert contacts[0]["conversationType"] == expected_type


@pytest.mark.parametrize(
    "uid",
    [
        "borrower-002",
        "broker-002",
        "underwriter-002",
    ],
)
def test_unrelated_users_cannot_retrieve_contacts(
    uid,
    authenticate,
    approved_application,
):
    with (
        authenticate(uid),
        patch(
            "app.messaging.get_application",
            return_value=approved_application,
        ),
        patch(
            "app.messaging.get_user_profile"
        ) as mock_get_profile,
    ):
        response = client.get(CONTACTS_ENDPOINT)

    assert response.status_code == 403

    # Do not retrieve participant profile information
    # for an unauthorised request.
    mock_get_profile.assert_not_called()


def test_nonexistent_application_returns_404(authenticate):
    with (
        authenticate("borrower-001"),
        patch(
            "app.messaging.get_application",
            return_value=None,
        ),
    ):
        response = client.get(CONTACTS_ENDPOINT)

    assert response.status_code == 404
    assert response.json()["detail"] == "Application not found"


def test_underwriter_cannot_contact_borrower_before_decision(
    authenticate,
    pending_application,
):
    with (
        authenticate("underwriter-001"),
        patch(
            "app.messaging.get_application",
            return_value=pending_application,
        ),
    ):
        response = client.get(CONTACTS_ENDPOINT)

    assert response.status_code == 403


# ---------------------------------------------------------
# Human underwriting decision tests
# ---------------------------------------------------------


def test_pending_application_has_no_final_decision(
    pending_application,
):
    assert not has_final_underwriter_decision(
        pending_application
    )


def test_approved_application_has_final_decision(
    approved_application,
):
    assert has_final_underwriter_decision(
        approved_application
    )


def test_rejected_application_has_final_decision(
    rejected_application,
):
    assert has_final_underwriter_decision(
        rejected_application
    )


@pytest.mark.parametrize(
    "missing_field",
    [
        "decidedBy",
        "decidedAt",
        "underwriterDecision",
    ],
)
def test_incomplete_underwriter_decision_does_not_enable_messaging(
    missing_field,
    approved_application,
):
    setattr(approved_application, missing_field, None)

    assert not has_final_underwriter_decision(
        approved_application
    )


# ---------------------------------------------------------
# Conversation participant authorisation
# ---------------------------------------------------------


@pytest.mark.parametrize(
    "uid,conversation_type",
    [
        ("borrower-001", ConversationType.BROKER),
        ("broker-001", ConversationType.BROKER),
        ("borrower-001", ConversationType.UNDERWRITER),
        ("underwriter-001", ConversationType.UNDERWRITER),
    ],
)
def test_authorised_conversation_participants(
    uid,
    conversation_type,
    profiles,
    approved_application,
):
    participants = require_participant_access(
        approved_application,
        conversation_type,
        profiles[uid],
    )

    assert uid in participants
    assert "borrower-001" in participants
    assert len(participants) == 2


@pytest.mark.parametrize(
    "uid,conversation_type",
    [
        ("borrower-002", ConversationType.BROKER),
        ("broker-002", ConversationType.BROKER),
        ("underwriter-002", ConversationType.UNDERWRITER),
        ("broker-001", ConversationType.UNDERWRITER),
        ("underwriter-001", ConversationType.BROKER),
    ],
)
def test_unauthorised_conversation_participants(
    uid,
    conversation_type,
    profiles,
    approved_application,
):
    with pytest.raises(HTTPException) as error:
        require_participant_access(
            approved_application,
            conversation_type,
            profiles[uid],
        )

    assert error.value.status_code == 403


def test_borrower_cannot_start_underwriter_conversation_before_decision(
    authenticate,
    pending_application,
):
    with (
        authenticate("borrower-001"),
        patch(
            "app.messaging.get_application",
            return_value=pending_application,
        ),
        patch("app.messaging.db") as mock_db,
    ):
        response = client.post(
            CREATE_CONVERSATION_ENDPOINT,
            json={"conversationType": "UNDERWRITER"},
        )

    assert response.status_code == 409

    assert response.json()["detail"] == (
        "Underwriter messaging is not yet available"
    )

    mock_db.collection.assert_not_called()


# ---------------------------------------------------------
# Conversation identity and persistence
# ---------------------------------------------------------


def test_conversation_id_is_deterministic():
    """Participant order must not produce duplicate conversations."""

    first_id = generate_conversation_id(
        APPLICATION_ID,
        ConversationType.BROKER,
        ["borrower-001", "broker-001"],
    )

    second_id = generate_conversation_id(
        APPLICATION_ID,
        ConversationType.BROKER,
        ["broker-001", "borrower-001"],
    )

    assert first_id == second_id


def test_different_conversation_types_have_different_ids():
    broker_id = generate_conversation_id(
        APPLICATION_ID,
        ConversationType.BROKER,
        ["borrower-001", "staff-001"],
    )

    underwriter_id = generate_conversation_id(
        APPLICATION_ID,
        ConversationType.UNDERWRITER,
        ["borrower-001", "staff-001"],
    )

    assert broker_id != underwriter_id


def test_different_applications_have_different_conversation_ids():
    first_id = generate_conversation_id(
        "APP-001",
        ConversationType.BROKER,
        ["borrower-001", "broker-001"],
    )

    second_id = generate_conversation_id(
        "APP-002",
        ConversationType.BROKER,
        ["borrower-001", "broker-001"],
    )

    assert first_id != second_id


def test_create_conversation_uses_trusted_participants(
    profiles,
    pending_application,
    broker_conversation,
):
    with (
        patch(
            "app.messaging.get_application",
            return_value=pending_application,
        ),
        patch(
            "app.messaging.get_user_profile",
            side_effect=profiles.get,
        ),
        patch("app.messaging.db") as mock_db,
        patch(
            "app.messaging.get_conversation",
            return_value=broker_conversation,
        ),
    ):
        result = create_or_get_conversation(
            APPLICATION_ID,
            ConversationType.BROKER,
            profiles["borrower-001"],
        )

    conversation_ref = (
        mock_db.collection.return_value
        .document.return_value
    )

    conversation_ref.create.assert_called_once()

    record = conversation_ref.create.call_args.args[0]

    assert record["applicationId"] == APPLICATION_ID
    assert record["conversationType"] == "BROKER"

    assert record["participantIds"] == [
        "borrower-001",
        "broker-001",
    ]

    assert result == broker_conversation


def test_duplicate_creation_returns_existing_conversation(
    profiles,
    pending_application,
    broker_conversation,
):
    with (
        patch(
            "app.messaging.get_application",
            return_value=pending_application,
        ),
        patch(
            "app.messaging.get_user_profile",
            side_effect=profiles.get,
        ),
        patch("app.messaging.db") as mock_db,
        patch(
            "app.messaging.get_conversation",
            return_value=broker_conversation,
        ) as mock_get_conversation,
    ):
        conversation_ref = (
            mock_db.collection.return_value
            .document.return_value
        )

        # Simulate Firestore rejecting an attempt to create
        # a document that already exists.
        conversation_ref.create.side_effect = AlreadyExists(
            "Conversation already exists"
        )

        result = create_or_get_conversation(
            APPLICATION_ID,
            ConversationType.BROKER,
            profiles["borrower-001"],
        )

    assert result == broker_conversation

    conversation_ref.create.assert_called_once()
    conversation_ref.set.assert_not_called()
    conversation_ref.update.assert_not_called()

    mock_get_conversation.assert_called_once()


def test_client_cannot_supply_participant_ids(authenticate):
    with (
        authenticate("borrower-001"),
        patch(
            "app.routers.messaging.create_or_get_conversation"
        ) as mock_create,
    ):
        response = client.post(
            CREATE_CONVERSATION_ENDPOINT,
            json={
                "conversationType": "BROKER",
                "participantIds": [
                    "borrower-001",
                    "broker-002",
                ],
            },
        )

    assert response.status_code == 422
    mock_create.assert_not_called()


# ---------------------------------------------------------
# Private conversation access
# ---------------------------------------------------------


@pytest.mark.parametrize(
    "uid",
    [
        "borrower-001",
        "broker-001",
    ],
)
def test_broker_conversation_can_be_retrieved_by_participants(
    uid,
    authenticate,
    pending_application,
    broker_conversation,
):
    snapshot = make_snapshot(broker_conversation)

    with (
        authenticate(uid),
        patch(
            "app.messaging.get_application",
            return_value=pending_application,
        ),
        patch("app.messaging.db") as mock_db,
    ):
        mock_db.collection.return_value.document.return_value.get.return_value = (
            snapshot
        )

        response = client.get(CONVERSATION_ENDPOINT)

    assert response.status_code == 200

    assert response.json()["participantIds"] == [
        "borrower-001",
        "broker-001",
    ]


def test_non_deciding_underwriter_cannot_read_private_conversation(
    authenticate,
    underwriter_conversation,
):
    snapshot = make_snapshot(underwriter_conversation)

    with (
        authenticate("underwriter-002"),
        patch("app.messaging.db") as mock_db,
        patch(
            "app.messaging.get_application"
        ) as mock_application,
    ):
        mock_db.collection.return_value.document.return_value.get.return_value = (
            snapshot
        )

        response = client.get(CONVERSATION_ENDPOINT)

    assert response.status_code == 403

    # Membership must be checked before loading the application.
    mock_application.assert_not_called()


def test_former_broker_loses_conversation_access(
    profiles,
    pending_application,
    broker_conversation,
):
    pending_application.brokerId = "broker-002"

    snapshot = make_snapshot(broker_conversation)

    with patch(
        "app.messaging.get_application",
        return_value=pending_application,
    ):
        with pytest.raises(HTTPException) as error:
            authorize_conversation_snapshot(
                snapshot,
                profiles["broker-001"],
            )

    assert error.value.status_code == 403


def test_outdated_conversation_is_rejected_for_borrower(
    profiles,
    pending_application,
    broker_conversation,
):
    pending_application.brokerId = "broker-002"

    snapshot = make_snapshot(broker_conversation)

    with patch(
        "app.messaging.get_application",
        return_value=pending_application,
    ):
        with pytest.raises(HTTPException) as error:
            authorize_conversation_snapshot(
                snapshot,
                profiles["borrower-001"],
            )

    assert error.value.status_code == 403


# ---------------------------------------------------------
# Message request validation
# ---------------------------------------------------------


@pytest.mark.parametrize(
    "payload",
    [
        {"message": ""},
        {"message": "   "},
        {"message": "a" * 2001},
        {},
        {
            "message": "Hello",
            "senderId": "another-user",
        },
        {
            "message": "Hello",
            "createdAt": "2026-01-01T10:00:00Z",
        },
    ],
)
def test_invalid_message_payloads_are_rejected(
    payload,
    authenticate,
):
    with (
        authenticate("borrower-001"),
        patch(
            "app.routers.messaging.send_message"
        ) as mock_send,
    ):
        response = client.post(
            MESSAGES_ENDPOINT,
            json=payload,
        )

    assert response.status_code == 422
    mock_send.assert_not_called()


def test_message_uses_authenticated_sender(
    authenticate,
    profiles,
):
    now = datetime.now(timezone.utc)

    message_record = {
        "messageId": "MSG-001",
        "conversationId": CONVERSATION_ID,
        "senderId": "borrower-001",
        "message": "Hello",
        "createdAt": now,
    }

    with (
        authenticate("borrower-001"),
        patch(
            "app.routers.messaging.send_message",
            return_value=message_record,
        ) as mock_send,
    ):
        response = client.post(
            MESSAGES_ENDPOINT,
            json={"message": "  Hello  "},
        )

    assert response.status_code == 201
    assert response.json()["senderId"] == "borrower-001"
    assert response.json()["message"] == "Hello"

    mock_send.assert_called_once_with(
        CONVERSATION_ID,
        "Hello",
        profiles["borrower-001"],
    )


def test_unrelated_user_cannot_send_message(
    authenticate,
    broker_conversation,
):
    snapshot = make_snapshot(broker_conversation)

    with (
        authenticate("borrower-002"),
        patch("app.messaging.db") as mock_db,
    ):
        mock_db.collection.return_value.document.return_value.get.return_value = (
            snapshot
        )

        response = client.post(
            MESSAGES_ENDPOINT,
            json={"message": "Unauthorised message"},
        )

    assert response.status_code == 403

    # No write transaction should begin for an unrelated user.
    mock_db.transaction.assert_not_called()


# ---------------------------------------------------------
# Atomic message persistence
# ---------------------------------------------------------


def test_message_and_conversation_preview_are_saved_together(
    profiles,
    pending_application,
    broker_conversation,
):
    conversation_snapshot = make_snapshot(
        broker_conversation
    )

    application_snapshot = MagicMock()
    application_snapshot.exists = True
    application_snapshot.id = APPLICATION_ID
    application_snapshot.to_dict.return_value = {}

    conversation_ref = MagicMock()
    conversation_ref.get.return_value = conversation_snapshot

    message_ref = (
        conversation_ref.collection.return_value
        .document.return_value
    )
    message_ref.id = "MSG-001"

    application_ref = MagicMock()
    application_ref.get.return_value = application_snapshot

    with (
        patch(
            "app.messaging.get_conversation",
            return_value=broker_conversation,
        ),
        patch(
            "app.messaging.LoanApplicationResponse",
            return_value=pending_application,
        ),
        patch("app.messaging.db") as mock_db,
        patch(
            "app.messaging.firestore.transactional",
            side_effect=lambda function: function,
        ),
    ):
        # Separate the application and conversation references.
        mock_db.collection.side_effect = lambda name: {
            "conversations": MagicMock(
                document=MagicMock(
                    return_value=conversation_ref
                )
            ),
            "applications": MagicMock(
                document=MagicMock(
                    return_value=application_ref
                )
            ),
        }[name]

        transaction = mock_db.transaction.return_value

        result = send_message(
            CONVERSATION_ID,
            "Test message",
            profiles["borrower-001"],
        )

    transaction.create.assert_called_once()
    transaction.update.assert_called_once()

    saved_record = transaction.create.call_args.args[1]
    preview = transaction.update.call_args.args[1]

    assert saved_record["senderId"] == "borrower-001"
    assert saved_record["message"] == "Test message"

    assert preview["lastMessage"] == "Test message"
    assert preview["lastMessageSenderId"] == "borrower-001"

    assert saved_record["createdAt"] == preview["lastMessageAt"]

    assert result.messageId == "MSG-001"
    assert result.senderId == "borrower-001"


# ---------------------------------------------------------
# Message retrieval and pagination
# ---------------------------------------------------------


def test_message_history_returns_paginated_results(
    profiles,
    broker_conversation,
):
    now = datetime.now(timezone.utc)

    documents = [
        make_message_snapshot(
            "MSG-003",
            "broker-001",
            "Newest message",
            now,
        ),
        make_message_snapshot(
            "MSG-002",
            "borrower-001",
            "Second message",
            now,
        ),
        make_message_snapshot(
            "MSG-001",
            "broker-001",
            "Oldest message",
            now,
        ),
    ]

    with (
        patch(
            "app.messaging.get_conversation",
            return_value=broker_conversation,
        ),
        patch("app.messaging.db") as mock_db,
    ):
        messages_ref = (
            mock_db.collection.return_value
            .document.return_value
            .collection.return_value
        )

        query = (
            messages_ref.order_by.return_value
            .order_by.return_value
        )

        query.limit.return_value.stream.return_value = documents

        result = get_messages(
            CONVERSATION_ID,
            profiles["borrower-001"],
            limit=2,
        )

    assert len(result.messages) == 2

    assert result.messages[0].messageId == "MSG-003"
    assert result.messages[1].messageId == "MSG-002"

    assert result.nextCursor == "MSG-002"

    query.limit.assert_called_once_with(3)


def test_final_message_page_has_no_cursor(
    profiles,
    broker_conversation,
):
    document = make_message_snapshot(
        "MSG-001",
        "borrower-001",
        "Only message",
        datetime.now(timezone.utc),
    )

    with (
        patch(
            "app.messaging.get_conversation",
            return_value=broker_conversation,
        ),
        patch("app.messaging.db") as mock_db,
    ):
        messages_ref = (
            mock_db.collection.return_value
            .document.return_value
            .collection.return_value
        )

        query = (
            messages_ref.order_by.return_value
            .order_by.return_value
        )

        query.limit.return_value.stream.return_value = [
            document
        ]

        result = get_messages(
            CONVERSATION_ID,
            profiles["borrower-001"],
            limit=30,
        )

    assert len(result.messages) == 1
    assert result.nextCursor is None


def test_message_cursor_is_applied_to_query(
    profiles,
    broker_conversation,
):
    cursor_document = make_message_snapshot(
        "MSG-002",
        "borrower-001",
        "Previous page boundary",
        datetime.now(timezone.utc),
    )

    with (
        patch(
            "app.messaging.get_conversation",
            return_value=broker_conversation,
        ),
        patch("app.messaging.db") as mock_db,
    ):
        messages_ref = (
            mock_db.collection.return_value
            .document.return_value
            .collection.return_value
        )

        messages_ref.document.return_value.get.return_value = (
            cursor_document
        )

        query = (
            messages_ref.order_by.return_value
            .order_by.return_value
        )

        query.start_after.return_value.limit.return_value.stream.return_value = []

        result = get_messages(
            CONVERSATION_ID,
            profiles["borrower-001"],
            limit=30,
            cursor="MSG-002",
        )

    messages_ref.document.assert_called_once_with("MSG-002")
    query.start_after.assert_called_once_with(cursor_document)

    assert result.messages == []
    assert result.nextCursor is None


def test_invalid_message_cursor_is_rejected(
    profiles,
    broker_conversation,
):
    with (
        patch(
            "app.messaging.get_conversation",
            return_value=broker_conversation,
        ),
        patch("app.messaging.db") as mock_db,
    ):
        messages_ref = (
            mock_db.collection.return_value
            .document.return_value
            .collection.return_value
        )

        messages_ref.document.return_value.get.return_value.exists = (
            False
        )

        with pytest.raises(HTTPException) as error:
            get_messages(
                CONVERSATION_ID,
                profiles["borrower-001"],
                cursor="UNKNOWN-MESSAGE",
            )

    assert error.value.status_code == 400


def test_unauthorised_message_history_is_rejected(
    authenticate,
    underwriter_conversation,
):
    snapshot = make_snapshot(
        underwriter_conversation
    )

    with (
        authenticate("underwriter-002"),
        patch("app.messaging.db") as mock_db,
    ):
        conversation_ref = (
            mock_db.collection.return_value
            .document.return_value
        )

        conversation_ref.get.return_value = snapshot

        response = client.get(MESSAGES_ENDPOINT)

    assert response.status_code == 403

    # The private messages must never be queried.
    conversation_ref.collection.assert_not_called()


@pytest.mark.parametrize("limit", [0, -1, 101])
def test_invalid_message_page_size(
    limit,
    authenticate,
):
    with (
        authenticate("borrower-001"),
        patch(
            "app.routers.messaging.get_messages"
        ) as mock_messages,
    ):
        response = client.get(
            MESSAGES_ENDPOINT,
            params={"limit": limit},
        )

    assert response.status_code == 422
    mock_messages.assert_not_called()


# ---------------------------------------------------------
# Conversation inbox
# ---------------------------------------------------------


def test_inbox_excludes_outdated_conversations(
    profiles,
    broker_conversation,
):
    valid_snapshot = make_snapshot(broker_conversation)

    outdated_snapshot = MagicMock()
    outdated_snapshot.id = "OUTDATED-CONVERSATION"

    with (
        patch("app.messaging.db") as mock_db,
        patch(
            "app.messaging.authorize_conversation_snapshot",
            side_effect=[
                broker_conversation,
                HTTPException(
                    status_code=403,
                    detail="Insufficient messaging permissions",
                ),
            ],
        ),
    ):
        collection = mock_db.collection.return_value

        collection.where.return_value.stream.return_value = [
            valid_snapshot,
            outdated_snapshot,
        ]

        result = list_conversations(
            profiles["borrower-001"]
        )

    assert len(result.conversations) == 1

    assert (
        result.conversations[0].conversationId
        == CONVERSATION_ID
    )

    # Inbox queries must be restricted to the current user's UID.
    collection.where.assert_called_once()

    participant_filter = (
        collection.where.call_args.kwargs["filter"]
    )

    assert participant_filter.field_path == "participantIds"
    assert participant_filter.op_string == "array_contains"
    assert participant_filter.value == "borrower-001"


# ---------------------------------------------------------
# Authentication
# ---------------------------------------------------------


def test_unauthenticated_messaging_request():
    original_overrides = app.dependency_overrides.copy()
    app.dependency_overrides.clear()

    try:
        with patch(
            "app.routers.messaging.list_conversations"
        ) as mock_list:
            response = client.get("/conversations")

        assert response.status_code in (401, 403)
        mock_list.assert_not_called()

    finally:
        app.dependency_overrides.clear()
        app.dependency_overrides.update(original_overrides)


def test_user_without_profile_cannot_access_messaging():
    original_overrides = app.dependency_overrides.copy()

    app.dependency_overrides[verify_firebase_token] = (
        lambda: {"uid": "unknown-user"}
    )

    try:
        with (
            patch(
                "app.permissions.get_user_profile",
                return_value=None,
            ),
            patch(
                "app.routers.messaging.list_conversations"
            ) as mock_list,
        ):
            response = client.get("/conversations")

        assert response.status_code == 403

        assert response.json()["detail"] == (
            "User profile not found"
        )

        mock_list.assert_not_called()

    finally:
        app.dependency_overrides.clear()
        app.dependency_overrides.update(original_overrides)
