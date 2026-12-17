package com.mortgee.al_mobile.ui.messaging.conversation

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mortgee.al_mobile.ui.theme.ALMobileTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ConversationMessageHistoryTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val labels = ConversationMessageHistoryLabels(
        loadingMessage = "Loading conversation history",
        emptyMessage = "No messages yet",
        unavailableMessage = "Message history is currently unavailable",
        outgoingAuthorLabel = "Sent by you",
        incomingAuthorLabel = "Received",
    )

    private val syntheticMessages = listOf(
        ConversationMessageItem(
            stableKey = "opaque-key-300",
            isAuthoredByMe = false,
            body = "Synthetic incoming first message.",
            formattedTime = "14:30",
        ),
        ConversationMessageItem(
            stableKey = "opaque-key-100",
            isAuthoredByMe = true,
            body = "Synthetic outgoing second message.",
            formattedTime = "09:05",
        ),
        ConversationMessageItem(
            stableKey = "opaque-key-200",
            isAuthoredByMe = false,
            body = "Synthetic incoming third message.",
            formattedTime = "11:45",
        ),
    )

    @Test
    fun loadingStateDisplaysLoadingLabelAndIndeterminateProgress() {
        composeRule.setContent {
            ALMobileTheme(dynamicColor = false) {
                ConversationMessageHistory(
                    state = ConversationMessageHistoryState.Loading,
                    labels = labels,
                )
            }
        }

        composeRule.onNodeWithText(labels.loadingMessage).assertIsDisplayed()
        composeRule
            .onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate))
            .assertIsDisplayed()
        composeRule.onNodeWithText(labels.emptyMessage).assertDoesNotExist()
        composeRule.onNodeWithText(labels.unavailableMessage).assertDoesNotExist()
    }

    @Test
    fun emptyStateAndLoadedEmptyListDisplayEmptyLabel() {
        var state by mutableStateOf<ConversationMessageHistoryState>(
            ConversationMessageHistoryState.Empty,
        )

        composeRule.setContent {
            ALMobileTheme(dynamicColor = false) {
                ConversationMessageHistory(
                    state = state,
                    labels = labels,
                )
            }
        }

        composeRule.onNodeWithText(labels.emptyMessage).assertIsDisplayed()
        composeRule.onNodeWithText(labels.loadingMessage).assertDoesNotExist()
        composeRule.onNodeWithText(labels.unavailableMessage).assertDoesNotExist()

        composeRule.runOnIdle {
            state = ConversationMessageHistoryState.Loaded(emptyList())
        }

        composeRule.onNodeWithText(labels.emptyMessage).assertIsDisplayed()
        composeRule.onNodeWithText(labels.loadingMessage).assertDoesNotExist()
        composeRule.onNodeWithText(labels.unavailableMessage).assertDoesNotExist()
    }

    @Test
    fun unavailableStateDisplaysUnavailableLabelWithoutInteractiveActions() {
        composeRule.setContent {
            ALMobileTheme(dynamicColor = false) {
                ConversationMessageHistory(
                    state = ConversationMessageHistoryState.Unavailable,
                    labels = labels,
                )
            }
        }

        composeRule.onNodeWithText(labels.unavailableMessage).assertIsDisplayed()
        composeRule.onNodeWithText(labels.loadingMessage).assertDoesNotExist()
        composeRule.onNodeWithText(labels.emptyMessage).assertDoesNotExist()
        composeRule.onNodeWithText("Retry").assertDoesNotExist()
        composeRule.onNodeWithText("Send").assertDoesNotExist()
    }

    @Test
    fun loadedStatePreservesInputOrderAndRendersAuthorBodyAndTimeWithoutDuplicateReading() {
        composeRule.setContent {
            ALMobileTheme(dynamicColor = false) {
                ConversationMessageHistory(
                    state = ConversationMessageHistoryState.Loaded(syntheticMessages),
                    labels = labels,
                )
            }
        }

        val firstNode = composeRule
            .onNodeWithText("Synthetic incoming first message.")
            .assertIsDisplayed()
            .fetchSemanticsNode()
        val secondNode = composeRule
            .onNodeWithText("Synthetic outgoing second message.")
            .assertIsDisplayed()
            .fetchSemanticsNode()
        val thirdNode = composeRule
            .onNodeWithText("Synthetic incoming third message.")
            .assertIsDisplayed()
            .fetchSemanticsNode()

        // Preserves caller-supplied order (14:30 -> 09:05 -> 11:45) without sorting.
        assertTrue(firstNode.boundsInRoot.top < secondNode.boundsInRoot.top)
        assertTrue(secondNode.boundsInRoot.top < thirdNode.boundsInRoot.top)

        // Incoming vs outgoing are distinct in layout alignment as well as explicit author label.
        assertTrue(secondNode.boundsInRoot.left > firstNode.boundsInRoot.left)
        assertTrue(secondNode.boundsInRoot.left > thirdNode.boundsInRoot.left)

        // Each merged message node exposes author label, body, and formatted time once with no duplicating contentDescription.
        assertMessageNodeSemantics(
            node = firstNode,
            expectedAuthor = labels.incomingAuthorLabel,
            expectedBody = "Synthetic incoming first message.",
            expectedTime = "14:30",
        )
        assertMessageNodeSemantics(
            node = secondNode,
            expectedAuthor = labels.outgoingAuthorLabel,
            expectedBody = "Synthetic outgoing second message.",
            expectedTime = "09:05",
        )
        assertMessageNodeSemantics(
            node = thirdNode,
            expectedAuthor = labels.incomingAuthorLabel,
            expectedBody = "Synthetic incoming third message.",
            expectedTime = "11:45",
        )
    }

    @Test
    fun internalKeysNeverAppearInDisplayedTextContentDescriptionsOrTestTags() {
        composeRule.setContent {
            ALMobileTheme(dynamicColor = false) {
                ConversationMessageHistory(
                    state = ConversationMessageHistoryState.Loaded(syntheticMessages),
                    labels = labels,
                )
            }
        }

        val forbiddenKeys = syntheticMessages.map { it.stableKey }
        val mergedNodes = collectNodes(composeRule.onRoot(useUnmergedTree = false).fetchSemanticsNode())
        val unmergedNodes = collectNodes(composeRule.onRoot(useUnmergedTree = true).fetchSemanticsNode())

        for (node in mergedNodes + unmergedNodes) {
            val texts = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
            val descriptions = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            val testTag = node.config.getOrNull(SemanticsProperties.TestTag)

            assertNull("Expected no testTag on history nodes", testTag)

            for (key in forbiddenKeys) {
                assertFalse("Key $key leaked in Text", texts.any { it.contains(key) })
                assertFalse(
                    "Key $key leaked in ContentDescription",
                    descriptions.any { it.contains(key) },
                )
            }
        }
    }

    @Test
    fun stateTransitionsReplaceVisibleContentCleanly() {
        var state by mutableStateOf<ConversationMessageHistoryState>(
            ConversationMessageHistoryState.Loading,
        )

        composeRule.setContent {
            ALMobileTheme(dynamicColor = false) {
                ConversationMessageHistory(
                    state = state,
                    labels = labels,
                )
            }
        }

        composeRule.onNodeWithText(labels.loadingMessage).assertIsDisplayed()

        composeRule.runOnIdle {
            state = ConversationMessageHistoryState.Loaded(syntheticMessages)
        }
        composeRule.onNodeWithText(labels.loadingMessage).assertDoesNotExist()
        composeRule.onNodeWithText("Synthetic incoming first message.").assertIsDisplayed()
        composeRule.onNodeWithText("Synthetic outgoing second message.").assertIsDisplayed()

        composeRule.runOnIdle {
            state = ConversationMessageHistoryState.Empty
        }
        composeRule.onNodeWithText("Synthetic incoming first message.").assertDoesNotExist()
        composeRule.onNodeWithText(labels.emptyMessage).assertIsDisplayed()

        composeRule.runOnIdle {
            state = ConversationMessageHistoryState.Unavailable
        }
        composeRule.onNodeWithText(labels.emptyMessage).assertDoesNotExist()
        composeRule.onNodeWithText(labels.unavailableMessage).assertIsDisplayed()
    }

    private fun assertMessageNodeSemantics(
        node: SemanticsNode,
        expectedAuthor: String,
        expectedBody: String,
        expectedTime: String,
    ) {
        val textValues = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
        assertEquals(
            listOf(expectedAuthor, expectedBody, expectedTime),
            textValues,
        )
        assertNull(node.config.getOrNull(SemanticsProperties.ContentDescription))
        assertNull(node.config.getOrNull(SemanticsProperties.TestTag))
    }

    private fun collectNodes(root: SemanticsNode): List<SemanticsNode> {
        val result = mutableListOf(root)
        for (child in root.children) {
            result.addAll(collectNodes(child))
        }
        return result
    }
}
