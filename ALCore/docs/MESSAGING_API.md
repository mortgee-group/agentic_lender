# AL-Core Messaging API

## 1. Overview

The AL-Core Messaging API provides private, application-related
communication between mortgage borrowers, assigned mortgage brokers,
and deciding bank underwriters.

Messaging is implemented using FastAPI, Firebase Authentication,
and Cloud Firestore.

The API supports:

- Retrieving eligible messaging contacts.
- Creating or retrieving private conversations.
- Retrieving a user's conversation inbox.
- Retrieving individual conversations.
- Sending messages.
- Retrieving paginated message history.

Messaging does not require interaction with AL-AI or the blockchain.

## 2. Base URL

Local development:

http://localhost:8000


Interactive API documentation:

http://localhost:8000/docs


## 3. Authentication

All messaging endpoints require a valid Firebase ID token.

Include the following HTTP headers:

```http
Authorization: Bearer <FIREBASE_ID_TOKEN>
Content-Type: application/json
```

AL-Core verifies the Firebase identity and retrieves the user's
registered profile from Firestore.

The authenticated UID determines the sender identity and
conversation access permissions.

Clients must not supply their own sender identity or participant IDs.

## 4. Messaging access rules

Two independent conversation types are supported:

| Type | Participants |
|---|---|
| BROKER | Borrower and assigned broker |
| UNDERWRITER | Borrower and deciding underwriter |

### Broker messaging

Broker messaging becomes available when an application has
an assigned broker.

The broker is identified by the application's brokerId field.

### Underwriter messaging

Underwriter messaging becomes available only after a formal
human underwriting decision has been recorded.

The deciding underwriter is identified by the application's
decidedBy field.

AL-Core also verifies decidedAt, underwriterDecision and
the application lifecycle status.

Both approved and rejected applications can support
post-decision underwriter messaging.

### Application lifecycle

| Lifecycle status | Broker | Underwriter |
|---|---|---|
| APPLIED | Available | Unavailable |
| AI_DELIBERATED | Available | Unavailable |
| UNDERWRITER_APPROVED | Available | Available |
| FUNDED | Available | Available |
| CLOSED | Available | Available if a human decision exists |

Broker availability requires a valid broker assignment.

Underwriters retain portfolio-wide application visibility,
but this does not grant access to private conversations.

Only eligible conversation participants can retrieve or
send messages.

## 5. Endpoint summary

| Method | Endpoint | Purpose |
|---|---|---|
| GET | /applications/{application_id}/contacts | Retrieve eligible contacts |
| POST | /applications/{application_id}/conversations | Create or retrieve conversation |
| GET | /conversations | Retrieve conversation inbox |
| GET | /conversations/{conversation_id} | Retrieve conversation metadata |
| POST | /conversations/{conversation_id}/messages | Send message |
| GET | /conversations/{conversation_id}/messages | Retrieve message history |

## 6. Retrieve application contacts

### Request

GET /applications/{application_id}/contacts

### Successful response

HTTP 200 OK

```json
{
  "applicationId": "APP-001",
  "contacts": [
    {
      "uid": "broker-001",
      "displayName": "Mortgage Broker",
      "role": "broker",
      "conversationType": "BROKER"
    },
    {
      "uid": "underwriter-001",
      "displayName": "Bank Underwriter",
      "role": "underwriter",
      "conversationType": "UNDERWRITER"
    }
  ]
}
```

Before the human underwriting decision, only the assigned
broker is available to the borrower.

Eligible brokers and deciding underwriters receive the
borrower as their available contact.

The frontend should use this endpoint to determine which
messaging options to display.

Do not hardcode messaging availability using lifecycle status alone.

## 7. Create or retrieve a conversation

### Request

POST /applications/{application_id}/conversations

### Broker conversation

```json
{
  "conversationType": "BROKER"
}
```

### Underwriter conversation

```json
{
  "conversationType": "UNDERWRITER"
}
```

### Successful response

HTTP 200 OK

```json
{
  "conversationId": "CONV-001",
  "applicationId": "APP-001",
  "conversationType": "BROKER",
  "participantIds": [
    "borrower-001",
    "broker-001"
  ],
  "createdAt": "2026-11-28T18:00:00Z",
  "updatedAt": "2026-11-28T18:00:00Z",
  "lastMessage": null,
  "lastMessageSenderId": null,
  "lastMessageAt": null
}
```

AL-Core derives participants from trusted application records.

Conversation creation is idempotent. Repeated requests
for the same application, conversation type and participants
return the existing conversation.

The frontend does not need to check whether a conversation
already exists before calling this endpoint.

## 8. Retrieve conversation inbox

### Request

GET /conversations

### Successful response

HTTP 200 OK

```json
{
  "conversations": [
    {
      "conversationId": "CONV-001",
      "applicationId": "APP-001",
      "conversationType": "BROKER",
      "participantIds": [
        "borrower-001",
        "broker-001"
      ],
      "createdAt": "2026-11-28T18:00:00Z",
      "updatedAt": "2026-11-28T18:05:00Z",
      "lastMessage": "Your mortgage application has been approved.",
      "lastMessageSenderId": "broker-001",
      "lastMessageAt": "2026-11-28T18:05:00Z"
    }
  ]
}
```

Conversations are ordered by their most recent update.

Only conversations accessible to the authenticated user
are returned.

The lastMessage fields can be used to display inbox previews.

An empty inbox returns:

```json
{
  "conversations": []
}
```

## 9. Retrieve an individual conversation

### Request

GET /conversations/{conversation_id}

### Successful response

HTTP 200 OK

Returns the same conversation metadata structure described
in Section 7.

The user must be an eligible participant in the conversation.

## 10. Send a message

### Request

POST /conversations/{conversation_id}/messages

```json
{
  "message": "Could you provide an update on my application?"
}
```

### Successful response

HTTP 201 Created

```json
{
  "messageId": "MSG-001",
  "conversationId": "CONV-001",
  "senderId": "borrower-001",
  "message": "Could you provide an update on my application?",
  "createdAt": "2026-11-28T18:10:00Z"
}
```

### Validation

- Messages must contain between 1 and 2,000 characters.
- Whitespace-only messages are rejected.
- Surrounding whitespace is removed.
- Unexpected request fields are rejected.
- Sender identity is assigned by AL-Core.
- Message timestamps are assigned by AL-Core.

The message and conversation preview are persisted
within the same Firestore transaction.

Repeated message submission requests may create duplicate
messages. Clients should prevent accidental repeated submissions
and avoid blindly retrying ambiguous failures.

## 11. Retrieve message history

### Request

GET /conversations/{conversation_id}/messages

### Query parameters

| Parameter | Required | Default | Description |
|---|---|---|---|
| limit | No | 30 | Messages per page, between 1 and 100 |
| cursor | No | None | Cursor returned by the previous page |

### Example

GET /conversations/CONV-001/messages?limit=30

### Successful response

HTTP 200 OK

```json
{
  "conversationId": "CONV-001",
  "messages": [
    {
      "messageId": "MSG-002",
      "conversationId": "CONV-001",
      "senderId": "broker-001",
      "message": "Your application has been approved.",
      "createdAt": "2026-11-28T18:15:00Z"
    },
    {
      "messageId": "MSG-001",
      "conversationId": "CONV-001",
      "senderId": "borrower-001",
      "message": "Could you provide an update?",
      "createdAt": "2026-11-28T18:10:00Z"
    }
  ],
  "nextCursor": null
}
```

Messages are returned in reverse chronological order,
with the newest message first.

The frontend may reverse the displayed order to implement
a traditional chat interface.

### Pagination

If nextCursor is not null, use it to retrieve older messages.

GET /conversations/CONV-001/messages?limit=30&cursor=MSG-002

The cursor must identify a message belonging to the
requested conversation.

When nextCursor is null, no older page is available.

Clients should use messageId to deduplicate messages when
combining pages or refreshing message history.

## 12. Error handling

| HTTP status | Meaning |
|---|---|
| 400 | Invalid message cursor |
| 401 | Missing or invalid authentication |
| 403 | Insufficient messaging permissions or missing profile |
| 404 | Application or conversation not found |
| 409 | Messaging unavailable or invalid participant state |
| 422 | Invalid request body or query parameter |
| 500 | Unexpected backend error |

Example unauthorised response:

```json
{
  "detail": "Insufficient messaging permissions"
}
```

Example unavailable underwriter conversation:

```json
{
  "detail": "Underwriter messaging is not yet available"
}
```

Validation errors may contain a structured detail array
rather than a single message string.

The frontend should handle these responses without exposing
private information or internal backend details.

## 13. Recommended AL-Mobile integration

1. Display a messaging option on the mortgage application screen.
2. Retrieve eligible contacts using the application contacts endpoint.
3. Display the broker and, when available, the deciding underwriter.
4. Create or retrieve a conversation when a contact is selected.
5. Retrieve the conversation's message history.
6. Compare senderId with the authenticated Firebase UID to
   distinguish incoming and outgoing messages.
7. Submit messages through the send-message endpoint.
8. Refresh message history periodically while the chat is open.
9. Load older messages using nextCursor.
10. Stop polling when the chat screen is no longer active.

The inbox endpoint can support a dedicated messaging screen.

## 14. Recommended AL-Web integration

### Broker portal

- Display a messaging action on referred client applications.
- Allow the assigned broker to communicate with the borrower.
- Provide an inbox containing accessible conversations.

### Underwriter portal

- Display a messaging action when the authenticated
  underwriter has made the application's final decision.
- Allow the deciding underwriter to communicate with the borrower.
- Provide an inbox containing accessible conversations.

Use the contacts endpoint to confirm eligibility.

A 403 response must not be treated as a failure of normal
portfolio-wide application access.

## 15. Refresh strategy

The current implementation uses REST-based messaging.

A suggested initial polling interval is five seconds
while a conversation is open.

The frontend should:

- Refresh the latest message page.
- Merge messages using their unique message IDs.
- Prevent overlapping polling requests.
- Stop polling when the screen is closed.
- Apply backoff when requests repeatedly fail.

WebSockets and push notifications are not currently implemented.

## 16. Firestore structure

```text
conversations/
    {conversationId}/
        applicationId
        conversationType
        participantIds
        createdAt
        updatedAt
        lastMessage
        lastMessageSenderId
        lastMessageAt

        messages/
            {messageId}/
                senderId
                message
                createdAt
```

The frontend should communicate through the AL-Core REST API
rather than directly modifying these Firestore collections.

## 17. Testing

Run the dedicated messaging test suite:

```powershell
python -m pytest tests/test_messaging.py -v
```

Run the complete regression suite:

```powershell
python -m pytest tests/ -q
```

At the time of implementation:

- 57 messaging tests passed.
- 182 total automated tests passed.
- Zero automated test failures.

Manual integration testing verified Firestore persistence,
two-way communication, participant authorisation,
conversation privacy and message pagination.

## 18. Current limitations

- REST polling is used instead of WebSockets.
- Push notifications are not implemented.
- Read receipts are not implemented.
- Message editing and deletion are not implemented.
- Message attachments are not implemented.
- The conversation inbox is not paginated.
- Message submission does not provide retry idempotency.
- Concurrent conversation creation and transaction retries
  require additional integration testing.
- Privileged user role assignment must be secured before
  shared deployment.
- Firestore security rules must prevent unauthorised direct
  client access to messaging records.

The messaging implementation is intended for the current
Agentic Lender college project prototype.