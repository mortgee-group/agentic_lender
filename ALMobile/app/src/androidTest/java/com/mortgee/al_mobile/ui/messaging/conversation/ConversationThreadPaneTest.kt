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
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.AnnotatedString
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mortgee.al_mobile.R
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.ui.theme.ALMobileTheme
import org.junit.Assert.assertEquals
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
