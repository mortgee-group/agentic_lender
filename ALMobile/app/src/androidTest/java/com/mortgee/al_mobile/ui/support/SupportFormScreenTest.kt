package com.mortgee.al_mobile.ui.support

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.AnnotatedString
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mortgee.al_mobile.R
import com.mortgee.al_mobile.data.network.SupportRequestReceiptDto
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.ui.theme.ALMobileTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SupportFormScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val owner = SessionKey("synthetic", 1)
    private var expected by mutableStateOf<SessionKey?>(owner)
    private var draft by mutableStateOf(SupportDraft(owner))
    private val subject = "  Example  "
    private val message = "  Question\nabout a form  "
    private val submitted = mutableListOf<SupportDraft>()
    private var backs = 0

    private fun show() {
        compose.setContent {
            ALMobileTheme(dynamicColor = false) {
                SupportFormScreen(
                    expectedOwner = expected,
                    draft = draft,
                    onEdit = { snapshot, title, body ->
                        assertSame(draft, snapshot)
                        draft = SupportDraft(owner, title, body)
                    },
                    onSubmit = {
                        assertSame(draft, it)
                        submitted.add(it)
                        draft = SupportDraft(owner, it.subject, it.message, SupportStatus.Sending)
                    },
                    onBack = { backs++ },
                )
            }
        }
    }

    private fun text(id: Int) = compose.onNodeWithText(context.getString(id))
    private fun raw(value: String) = compose.onNode(
        SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(value)),
    )

    @Test
    fun editAndSubmitExactSnapshotThenDisableDuringSubmission() {
        show()
        text(R.string.support_privacy).assertExists()
        text(R.string.support_subject).assertExists()
        text(R.string.support_message).assertExists()
        text(R.string.support_submit).assertIsNotEnabled()
        val fields = compose.onAllNodes(hasSetTextAction())
        fields[0].performScrollTo().performClick().performTextReplacement(subject)
        text(R.string.support_submit).assertIsNotEnabled()
        fields[1].performScrollTo().performClick().performTextReplacement(message)
        text(R.string.support_submit).performScrollTo().assertIsEnabled().performClick()
        text(R.string.support_sending).assertIsNotEnabled()
        raw(subject).assertIsNotEnabled()
        raw(message).assertIsNotEnabled()
        compose.runOnIdle {
            assertEquals(subject, submitted.single().subject)
            assertEquals(message, submitted.single().message)
        }
    }

    @Test
    fun countsTrimmedCodePointsWithoutClippingAndRejectsWhitespace() {
        val long = "🌍".repeat(121)
        draft = SupportDraft(owner, "  $long  ", "\u0085\u3000")
        show()
        raw("  $long  ").assertExists()
        compose.onNodeWithText(context.getString(R.string.support_count, 121, 120)).assertExists()
        text(R.string.support_subject_error).assertExists()
        text(R.string.support_message_error).assertExists()
        text(R.string.support_submit).assertIsNotEnabled()
        compose.runOnIdle { draft = SupportDraft(owner, subject, "x".repeat(2001)) }
        raw("x".repeat(2001)).assertExists()
        text(R.string.support_message_error).assertExists()
        text(R.string.support_submit).assertIsNotEnabled()
    }

    @Test
    fun unknownRetainsBothFieldsAndOffersOnlyBack() {
        draft = SupportDraft(owner, subject, message, SupportStatus.Unknown)
        show()
        text(R.string.support_unknown).performScrollTo().assertIsDisplayed()
        raw(subject).assertIsNotEnabled()
        raw(message).assertIsNotEnabled()
        text(R.string.support_submit).assertDoesNotExist()
        compose.onNodeWithContentDescription(context.getString(R.string.support_back)).performClick()
        compose.runOnIdle {
            assertEquals(1, backs)
            assertEquals(0, submitted.size)
        }
    }

    @Test
    fun deniedAndInvalidKeepRawTextWithoutEnablingImmediateResubmit() {
        show()
        for ((status, label) in listOf(
            SupportStatus.Denied to R.string.support_denied,
            SupportStatus.Invalid to R.string.support_invalid,
        )) {
            compose.runOnIdle { draft = SupportDraft(owner, subject, message, status) }
            text(label).performScrollTo().assertIsDisplayed()
            raw(subject).assertIsEnabled()
            raw(message).assertIsEnabled()
            text(R.string.support_submit).assertIsNotEnabled()
        }
    }

    @Test
    fun confirmedShowsRecordedStateOnlyToCurrentOwner() {
        val receipt = SupportRequestReceiptDto("sample", "SUBMITTED", "2026-12-19T10:00:00Z")
        draft = SupportDraft(owner, status = SupportStatus.Submitted(receipt))
        show()
        text(R.string.support_submitted).assertIsDisplayed()
        text(R.string.support_submit).assertDoesNotExist()
        compose.onAllNodes(hasSetTextAction()).assertCountEquals(0)
        compose.runOnIdle { expected = owner.copy(generation = 2) }
        text(R.string.support_submitted).assertDoesNotExist()
        text(R.string.support_unavailable).assertIsDisplayed()
    }

    @Test
    fun staleOrMissingOwnerCannotSeeOrSubmitDraft() {
        draft = SupportDraft(owner, subject, message)
        expected = SessionKey("other", 2)
        show()
        for (key in listOf(expected, owner.copy(generation = 3), null)) {
            compose.runOnIdle { expected = key }
            text(R.string.support_unavailable).assertIsDisplayed()
            raw(subject).assertDoesNotExist()
            raw(message).assertDoesNotExist()
            text(R.string.support_submit).assertDoesNotExist()
        }
    }
}
