package com.mortgee.al_mobile.ui.messaging

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.compose.ui.test.junit4.createComposeRule
import com.mortgee.al_mobile.data.network.ConversationType
import com.mortgee.al_mobile.data.network.model.MessagingContactDto
import com.mortgee.al_mobile.data.session.SessionKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MessagingContactsPaneTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun rolesFollowServerOrderWithoutIdentityOrActions() {
        val contacts = listOf(
            MessagingContactDto("hidden-a", "hidden-name-a", "underwriter", "UNDERWRITER"),
            MessagingContactDto("hidden-b", "hidden-name-b", "broker", "BROKER"),
        )
        val state = MessagingContactsUiState(
            SessionKey("hidden-owner", 1L),
            "hidden-application",
            ContactsStatus.Available(contacts),
        )
        compose.setContent {
            MessagingContactsPane(state, onRetry = { error("Unexpected retry") })
        }

        val officer = compose.onNodeWithText("Lending officer").assertIsDisplayed()
        val broker = compose.onNodeWithText("Broker").assertIsDisplayed()
        assertTrue(officer.fetchSemanticsNode().boundsInRoot.bottom <= broker.fetchSemanticsNode().boundsInRoot.top)
        compose.onAllNodesWithText("hidden-", substring = true, useUnmergedTree = true).assertCountEquals(0)
        compose.onAllNodes(hasClickAction()).assertCountEquals(0)
    }

    @Test
    fun onlyTransientFailureOffersRetryAtLargeTextSize() {
        var status by mutableStateOf<ContactsStatus>(ContactsStatus.Idle)
        var retries = 0
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                MessagingContactsPane(MessagingContactsUiState(status = status), onRetry = { retries++ })
            }
        }

        compose.onNodeWithText("Retry").assertDoesNotExist()
        val cases = listOf(
            ContactsStatus.Loading to "Loading contacts…",
            ContactsStatus.Empty to "No contacts are available yet.",
            ContactsStatus.Unsupported to "This app can’t display the available contact types.",
            ContactsStatus.Unavailable to "Contacts are unavailable for this application.",
            ContactsStatus.SignInRequired to "Sign in to view your contacts.",
            ContactsStatus.Stale to "Your session changed. Reopen the application to view contacts.",
        )
        for ((next, label) in cases) {
            compose.runOnIdle { status = next }
            compose.onNodeWithText(label).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Retry").assertDoesNotExist()
        }

        compose.runOnIdle { status = ContactsStatus.TransientFailure }
        compose.onNodeWithText("Retry").performScrollTo().assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp).performClick()
        compose.runOnIdle {
            assertEquals(1, retries)
            status = ContactsStatus.Loading
        }
        compose.onNodeWithText("Retry").assertDoesNotExist()
    }

    @Test
    fun optionalRoleSpecificActionsRespectDisabledAndBusyStates() {
        val contacts = listOf(
            MessagingContactDto("hidden-a", "hidden-name-a", "underwriter", "UNDERWRITER"),
            MessagingContactDto("hidden-b", "hidden-name-b", "broker", "BROKER"),
        )
        val state = MessagingContactsUiState(
            SessionKey("hidden-owner", 1L),
            "hidden-application",
            ContactsStatus.Available(contacts),
        )
        val selected = mutableListOf<ConversationType>()
        var busy by mutableStateOf(false)
        var disabled by mutableStateOf(setOf(ConversationType.BROKER))
        var statusMessage by mutableStateOf<String?>(null)
        var verifyRetries = 0
        var showVerifyRetry by mutableStateOf(false)

        compose.setContent {
            MessagingContactsPane(
                state = state,
                onRetry = { error("Unexpected retry") },
                onSelectConversation = { selected.add(it) },
                isConversationActionBusy = busy,
                disabledConversationTypes = disabled,
                conversationStatusMessage = statusMessage,
                onRetryConversationVerification = if (showVerifyRetry) {
                    { verifyRetries++ }
                } else {
                    null
                },
            )
        }

        val underwriterAction = compose.onNodeWithText("Message lending officer")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertIsEnabled()
        val brokerAction = compose.onNodeWithText("Message broker")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertIsNotEnabled()
        assertTrue(
            underwriterAction.fetchSemanticsNode().boundsInRoot.bottom <=
                brokerAction.fetchSemanticsNode().boundsInRoot.top,
        )
        compose.onAllNodesWithText("hidden-", substring = true, useUnmergedTree = true).assertCountEquals(0)

        underwriterAction.performClick()
        brokerAction.performClick()
        compose.runOnIdle {
            assertEquals(listOf(ConversationType.UNDERWRITER), selected)
            busy = true
            disabled = emptySet()
            statusMessage = "Opening conversation…"
        }

        compose.onNodeWithText("Opening conversation…").assertIsDisplayed()
        compose.onNodeWithText("Message lending officer").assertIsNotEnabled().performClick()
        compose.onNodeWithText("Message broker").assertIsNotEnabled().performClick()
        compose.runOnIdle {
            assertEquals(listOf(ConversationType.UNDERWRITER), selected)
            busy = false
            showVerifyRetry = true
            statusMessage = "Couldn’t verify this conversation. Please try again."
        }

        compose.onNodeWithText("Retry verification")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        compose.runOnIdle {
            assertEquals(1, verifyRetries)
        }
    }
}
