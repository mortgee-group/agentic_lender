package com.mortgee.al_mobile.ui.messaging.conversation

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mortgee.al_mobile.ui.theme.ALMobileTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ConversationMessageComposerTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val labels = ConversationMessageComposerLabels(
        messageLabel = "Message",
        sendActionLabel = "Send",
        sendingActionLabel = "Sending",
        refreshActionLabel = "Refresh conversation",
        blankSupportingText = "Enter a message to send.",
        readySupportingText = "Ready to send.",
        sendingSupportingText = "Sending message. Sending another message is disabled until this completes.",
        unconfirmedSupportingText = "Delivery outcome is unknown. Refresh conversation to check before taking further action.",
        unavailableSupportingText = "Messaging is currently unavailable.",
        formatTooLongSupportingText = { count, max ->
            "Message is $count of $max characters. Shorten your message to send."
        },
        formatCodePointCount = { count, max ->
            "$count / $max"
        },
    )

    @Test
    fun readyValidDraftSendsTrimmedBodyAndDoesNotAutoClearRawDraft() {
        val rawDraft = "\u00A0\u0085  Synthetic composer body  \u202F\n"
        var draft by mutableStateOf(rawDraft)
        val sentBodies = mutableListOf<String>()
        var refreshCount = 0

        composeRule.setContent {
            ALMobileTheme(dynamicColor = false) {
                ConversationMessageComposer(
                    draft = draft,
                    status = ConversationMessageComposerStatus.Ready,
                    labels = labels,
                    onDraftChange = { draft = it },
                    onSend = { sentBodies.add(it) },
                    onRefresh = { refreshCount += 1 },
                )
            }
        }

        composeRule.onNodeWithText(labels.messageLabel).assertIsDisplayed()
        composeRule.onNodeWithText(labels.readySupportingText).assertIsDisplayed()
        composeRule.onNodeWithText("23 / 2000").assertIsDisplayed()

        val sendButton = composeRule.onNodeWithText(labels.sendActionLabel)
        sendButton
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        assertEquals(listOf("Synthetic composer body"), sentBodies)
        assertEquals(0, refreshCount)
        assertEquals(rawDraft, draft)
        assertEquals(rawDraft, currentEditableText())
    }

    @Test
    fun emptyAndPythonWhitespaceOnlyDraftsBlockSendAndPreserveRawDraft() {
        val whitespaceCases = listOf(
            "",
            "   \t\n\r  ",
            "\u00A0\u0085\u2007\u202F\u3000",
        )
        var draft by mutableStateOf(whitespaceCases.first())
        val sentBodies = mutableListOf<String>()

        composeRule.setContent {
            ALMobileTheme(dynamicColor = false) {
                ConversationMessageComposer(
                    draft = draft,
                    status = ConversationMessageComposerStatus.Ready,
                    labels = labels,
                    onDraftChange = { draft = it },
                    onSend = { sentBodies.add(it) },
                    onRefresh = {},
                )
            }
        }

        for (rawWhitespace in whitespaceCases) {
            composeRule.runOnIdle {
                draft = rawWhitespace
            }

            composeRule.onNodeWithText(labels.messageLabel).assertIsDisplayed()
            composeRule.onNodeWithText(labels.blankSupportingText).assertIsDisplayed()
            composeRule.onNodeWithText("0 / 2000").assertIsDisplayed()
            composeRule
                .onNodeWithText(labels.sendActionLabel)
                .assertIsDisplayed()
                .assertIsNotEnabled()
                .performClick()

            assertEquals(rawWhitespace, currentEditableText())
        }

        assertTrue(sentBodies.isEmpty())
    }

    @Test
    fun supplementaryGlyphsCountUnicodeCodePointsNotUtf16UnitsAt2000And2001Boundary() {
        val glyph = "\uD83D\uDE00" // U+1F600: 1 Unicode code point, 2 UTF-16 code units.
        val validNormalized = glyph.repeat(CONVERSATION_MESSAGE_MAX_LENGTH)
        val validRawWithOuterWhitespace = "\u00A0\u0085 $validNormalized \u202F"
        val tooLongRaw = glyph.repeat(CONVERSATION_MESSAGE_MAX_LENGTH + 1)

        assertEquals(4000, validNormalized.length)
        assertEquals(2000, validNormalized.codePointCount(0, validNormalized.length))
        assertEquals(4002, tooLongRaw.length)
        assertEquals(2001, tooLongRaw.codePointCount(0, tooLongRaw.length))

        var draft by mutableStateOf(validRawWithOuterWhitespace)
        val sentBodies = mutableListOf<String>()

        composeRule.setContent {
            ALMobileTheme(dynamicColor = false) {
                ConversationMessageComposer(
                    draft = draft,
                    status = ConversationMessageComposerStatus.Ready,
                    labels = labels,
                    onDraftChange = { draft = it },
                    onSend = { sentBodies.add(it) },
                    onRefresh = {},
                )
            }
        }

        composeRule.onNodeWithText("2000 / 2000").assertIsDisplayed()
        composeRule
            .onNodeWithText(labels.sendActionLabel)
            .assertIsEnabled()
            .performClick()

        assertEquals(listOf(validNormalized), sentBodies)
        assertEquals(validRawWithOuterWhitespace, currentEditableText())

        composeRule.runOnIdle {
            draft = tooLongRaw
        }

        composeRule
            .onNodeWithText(labels.formatTooLongSupportingText(2001, 2000))
            .assertIsDisplayed()
        composeRule.onNodeWithText("2001 / 2000").assertIsDisplayed()
        composeRule
            .onNodeWithText(labels.sendActionLabel)
            .assertIsNotEnabled()
            .performClick()

        assertEquals(1, sentBodies.size)
        assertEquals(tooLongRaw, currentEditableText())
    }

    @Test
    fun bmpBoundaryAt2000AllowsSendAnd2001BlocksSendWithoutTruncatingDraft() {
        val valid2000 = "a".repeat(CONVERSATION_MESSAGE_MAX_LENGTH)
        val invalid2001 = "a".repeat(CONVERSATION_MESSAGE_MAX_LENGTH + 1)
        var draft by mutableStateOf(valid2000)
        val sentBodies = mutableListOf<String>()

        composeRule.setContent {
            ALMobileTheme(dynamicColor = false) {
                ConversationMessageComposer(
                    draft = draft,
                    status = ConversationMessageComposerStatus.Ready,
                    labels = labels,
                    onDraftChange = { draft = it },
                    onSend = { sentBodies.add(it) },
                    onRefresh = {},
                )
            }
        }

        composeRule.onNodeWithText(labels.sendActionLabel).assertIsEnabled().performClick()
        assertEquals(listOf(valid2000), sentBodies)

        composeRule.runOnIdle {
            draft = invalid2001
        }

        composeRule
            .onNodeWithText(labels.formatTooLongSupportingText(2001, 2000))
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(labels.sendActionLabel)
            .assertIsNotEnabled()
            .performClick()

        assertEquals(1, sentBodies.size)
        assertEquals(invalid2001, currentEditableText())
    }

    @Test
    fun draftEditsForwardRawInputWithoutTruncationOrStripping() {
        var draft by mutableStateOf("")
        val observedDrafts = mutableListOf<String>()

        composeRule.setContent {
            ALMobileTheme(dynamicColor = false) {
                ConversationMessageComposer(
                    draft = draft,
                    status = ConversationMessageComposerStatus.Ready,
                    labels = labels,
                    onDraftChange = { updated ->
                        observedDrafts.add(updated)
                        draft = updated
                    },
                    onSend = {},
                    onRefresh = {},
                )
            }
        }

        composeRule.onNode(hasSetTextAction()).performTextInput("  hello  ")

        assertEquals(listOf("  hello  "), observedDrafts)
        assertEquals("  hello  ", currentEditableText())
    }

    @Test
    fun sendingStatusBlocksSendPreservesDraftAndShowsProgress() {
        val rawDraft = "Synthetic draft in flight"
        val sentBodies = mutableListOf<String>()
        var refreshCount = 0

        composeRule.setContent {
            ALMobileTheme(dynamicColor = false) {
                ConversationMessageComposer(
                    draft = rawDraft,
                    status = ConversationMessageComposerStatus.Sending,
                    labels = labels,
                    onDraftChange = {},
                    onSend = { sentBodies.add(it) },
                    onRefresh = { refreshCount += 1 },
                )
            }
        }

        composeRule.onNodeWithText(labels.messageLabel).assertIsDisplayed()
        composeRule.onNodeWithText(labels.sendingSupportingText).assertIsDisplayed()
        composeRule
            .onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate))
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(labels.sendingActionLabel)
            .assertIsDisplayed()
            .assertIsNotEnabled()
            .performClick()
        composeRule.onNodeWithText(labels.sendActionLabel).assertDoesNotExist()
        composeRule.onNodeWithText(labels.refreshActionLabel).assertDoesNotExist()

        assertEquals(rawDraft, currentEditableText())
        assertTrue(sentBodies.isEmpty())
        assertEquals(0, refreshCount)
    }

    @Test
    fun unconfirmedStatusWithholdsSendOffersOnlyRefreshAndPreservesDraft() {
        val rawDraft = "Synthetic unconfirmed draft"
        val sentBodies = mutableListOf<String>()
        var refreshCount = 0

        composeRule.setContent {
            ALMobileTheme(dynamicColor = false) {
                ConversationMessageComposer(
                    draft = rawDraft,
                    status = ConversationMessageComposerStatus.Unconfirmed,
                    labels = labels,
                    onDraftChange = {},
                    onSend = { sentBodies.add(it) },
                    onRefresh = { refreshCount += 1 },
                )
            }
        }

        composeRule.onNodeWithText(labels.messageLabel).assertIsDisplayed()
        composeRule.onNodeWithText(labels.unconfirmedSupportingText).assertIsDisplayed()
        composeRule.onNodeWithText(labels.sendActionLabel).assertDoesNotExist()
        composeRule.onNodeWithText(labels.sendingActionLabel).assertDoesNotExist()

        composeRule
            .onNodeWithText(labels.refreshActionLabel)
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        assertEquals(1, refreshCount)
        assertTrue(sentBodies.isEmpty())
        assertEquals(rawDraft, currentEditableText())
    }

    @Test
    fun unavailableStatusBlocksSendHidesRefreshAndPreservesDraft() {
        val rawDraft = "Synthetic unavailable draft"
        val sentBodies = mutableListOf<String>()
        var refreshCount = 0

        composeRule.setContent {
            ALMobileTheme(dynamicColor = false) {
                ConversationMessageComposer(
                    draft = rawDraft,
                    status = ConversationMessageComposerStatus.Unavailable,
                    labels = labels,
                    onDraftChange = {},
                    onSend = { sentBodies.add(it) },
                    onRefresh = { refreshCount += 1 },
                )
            }
        }

        composeRule.onNodeWithText(labels.messageLabel).assertIsDisplayed()
        composeRule.onNodeWithText(labels.unavailableSupportingText).assertIsDisplayed()
        composeRule
            .onNodeWithText(labels.sendActionLabel)
            .assertIsDisplayed()
            .assertIsNotEnabled()
            .performClick()
        composeRule.onNodeWithText(labels.refreshActionLabel).assertDoesNotExist()

        assertEquals(rawDraft, currentEditableText())
        assertTrue(sentBodies.isEmpty())
        assertEquals(0, refreshCount)
    }

    private fun currentEditableText(): String =
        composeRule
            .onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.EditableText))
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsProperties.EditableText)
            ?.text
            .orEmpty()
}
