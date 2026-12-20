package com.mortgee.al_mobile.ui.messaging.conversation

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.text.AnnotatedString
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mortgee.al_mobile.R
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.ui.theme.ALMobileTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ConversationThreadPaneTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val rawDraft = "  Synthetic thread draft  "
    private var draft by mutableStateOf(rawDraft)
    private var history by mutableStateOf<ConversationThreadHistory>(ConversationThreadHistory.Empty)
    private val calls = mutableListOf<String>()

    private fun show(status: ConversationMessageComposerStatus) {
        composeRule.setContent {
            ALMobileTheme(dynamicColor = false) {
                ConversationThreadPane(
                    owner = SessionKey("synthetic-owner", 1L),
                    conversationId = "synthetic-thread",
                    history = history,
                    draft = draft,
                    composerStatus = status,
                    onDraftChange = {
                        calls.add("edit")
                        draft = it
                    },
                    onSend = { calls.add("send") },
                    onRefresh = {
                        calls.add("refresh")
                        history = ConversationThreadHistory.Loading
                    },
                    onBack = { calls.add("back") },
                )
            }
        }
    }

    private fun draftField() = composeRule.onNode(
        SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(rawDraft)),
    )

    private fun message(id: String, text: String) = ConversationThreadMessage(
        conversationId = "synthetic-thread",
        messageId = id,
        senderId = "synthetic-other",
        body = text,
        createdAt = "2026-01-01T10:00:00Z",
    )

    private fun bounds(text: String) =
        composeRule.onNodeWithText(text).assertIsDisplayed().fetchSemanticsNode().boundsInRoot

    private fun refreshWith(messages: List<ConversationThreadMessage>) {
        composeRule.onNodeWithText(context.getString(R.string.conversation_thread_refresh)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.conversation_thread_loading)).assertIsDisplayed()
        composeRule.runOnIdle { history = ConversationThreadHistory.Loaded(messages) }
    }

    @Test
    fun newestFirstPageShowsOldAboveNewAndRefreshPutsLatestByComposer() {
        val page = listOf(message("z", "New message"), message("a", "Old message"))
        history = ConversationThreadHistory.Loaded(page)
        show(ConversationMessageComposerStatus.Ready)
        val bottom = bounds("New message").bottom
        assertTrue(bounds("Old message").bottom < bounds("New message").top)

        refreshWith(listOf(message("m", "Latest message")) + page)
        val latest = bounds("Latest message")
        assertTrue(bounds("New message").bottom < latest.top)
        assertEquals(bottom, latest.bottom, 1f)
        assertTrue(latest.bottom <= draftField().fetchSemanticsNode().boundsInRoot.top)
        composeRule.runOnIdle { assertEquals(listOf("refresh"), calls) }
    }

    @Test
    fun longHistoryFollowsNewMessagesUntilReaderScrollsToOlderRows() {
        val page = List(40) { message("opaque-$it", "History row $it") }
        history = ConversationThreadHistory.Loaded(page)
        show(ConversationMessageComposerStatus.Ready)
        val bottom = bounds("History row 0").bottom
        val updated = listOf(message("next", "New arrival")) + page
        composeRule.runOnIdle { history = ConversationThreadHistory.Loaded(updated) }
        assertEquals(bottom, bounds("New arrival").bottom, 1f)

        composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(18)
        val anchor = bounds("History row 17").bottom
        refreshWith(listOf(message("later", "Later arrival")) + updated)
        assertEquals(anchor, bounds("History row 17").bottom, 1f)
        composeRule.onNodeWithText("Later arrival").assertDoesNotExist()
    }

    @Test
    fun backOnlyInvokesHostBackWithoutChangingDraft() {
        show(ConversationMessageComposerStatus.Ready)
        draftField().assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.conversation_thread_send)).assertIsEnabled()
        composeRule.onNodeWithText(context.getString(R.string.conversation_thread_back))
            .assertIsDisplayed().assertIsEnabled().performClick()

        draftField().assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals(listOf("back"), calls)
            assertEquals(rawDraft, draft)
        }
    }

    @Test
    fun unconfirmedKeepsRawDraftAndOffersOneReadOnlyRefreshWithoutSend() {
        show(ConversationMessageComposerStatus.Unconfirmed)
        val refresh = context.getString(R.string.conversation_thread_refresh)
        val send = context.getString(R.string.conversation_thread_send)
        composeRule.onNodeWithText(context.getString(R.string.conversation_thread_unknown)).assertIsDisplayed()
        draftField().assertIsDisplayed().assertIsNotEnabled()
        composeRule.onNodeWithText(send).assertDoesNotExist()
        composeRule.onAllNodesWithText(refresh).assertCountEquals(1)
        composeRule.onNodeWithText(refresh).assertIsDisplayed().assertIsEnabled().performClick()

        draftField().assertIsDisplayed().assertIsNotEnabled()
        composeRule.onNodeWithText(send).assertDoesNotExist()
        composeRule.runOnIdle {
            assertEquals(listOf("refresh"), calls)
            assertEquals(rawDraft, draft)
        }
    }
}
