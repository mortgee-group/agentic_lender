package com.mortgee.al_mobile.ui.messaging.conversation

import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performTextInput
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mortgee.al_mobile.R
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.ui.theme.ALMobileTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ConversationThreadInsetsTest {
    @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val page = listOf(message("old", "Synthetic old message"))
    private var history by mutableStateOf<ConversationThreadHistory>(ConversationThreadHistory.Loaded(page))
    private var refreshCalls = 0
    private var draft by mutableStateOf("Synthetic draft")

    private fun message(id: String, body: String) = ConversationThreadMessage(
        conversationId = "fixture-thread", messageId = id, senderId = "fixture-other",
        body = body, createdAt = "2026-01-01T10:00:00Z",
    )

    private fun show() {
        composeRule.activityRule.scenario.onActivity { activity ->
            activity.enableEdgeToEdge()
            activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                .show(WindowInsetsCompat.Type.systemBars())
        }
        composeRule.setContent {
            ALMobileTheme(dynamicColor = false) {
                ConversationThreadPane(
                    owner = SessionKey("fixture-owner", 1L), conversationId = "fixture-thread",
                    history = history, draft = draft,
                    composerStatus = ConversationMessageComposerStatus.Ready,
                    onDraftChange = { draft = it }, onSend = { error("No send expected") },
                    onRefresh = { refreshCalls++; history = ConversationThreadHistory.Loading },
                    onBack = {},
                )
            }
        }
    }

    private fun text(id: Int) = composeRule.onNodeWithText(composeRule.activity.getString(id))
    private fun field() = composeRule.onNode(hasSetTextAction())
    private fun insets(): WindowInsetsCompat? = composeRule.runOnUiThread {
        ViewCompat.getRootWindowInsets(composeRule.activity.window.decorView)
    }

    private fun bounds(id: Int): Rect = text(id).assertIsDisplayed().fetchSemanticsNode().boundsInWindow

    private fun assertControlsInsideSafeWindow() {
        val current = checkNotNull(insets())
        val safe = current.getInsets(WindowInsetsCompat.Type.systemBars() or
            WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
        val root = composeRule.onRoot().fetchSemanticsNode().boundsInWindow
        val height = composeRule.runOnUiThread { composeRule.activity.window.decorView.height }
        // The tested composition really fills the edge-to-edge window; parent padding cannot mask a regression.
        assertEquals(0f, root.top, 1f)
        assertTrue("System top inset must be positive", safe.top > 0)
        for (control in listOf(R.string.conversation_thread_back, R.string.conversation_thread_refresh)) {
            assertTrue("Top control must be inside safe area", bounds(control).top >= safe.top - 1f)
        }
        assertTrue("Composer field must stay above the bottom inset",
            field().assertIsDisplayed().fetchSemanticsNode().boundsInWindow.bottom <= height - safe.bottom + 1f)
        assertTrue("Send action must stay above the bottom inset",
            bounds(R.string.conversation_thread_send).bottom <= height - safe.bottom + 1f)
    }

    @Test fun physicalRefreshTapBelowStatusBarShowsNewReplyExactlyOnce() {
        show()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            val current = insets()
            current != null && current.isVisible(WindowInsetsCompat.Type.statusBars()) &&
                current.getInsets(WindowInsetsCompat.Type.statusBars()).top > 0
        }
        assertControlsInsideSafeWindow()
        text(R.string.conversation_thread_refresh).assertIsEnabled().performTouchInput { click(center) }
        text(R.string.conversation_thread_loading).assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals(1, refreshCalls)
            history = ConversationThreadHistory.Loaded(listOf(message("new", "Synthetic new reply")) + page)
        }
        val old = composeRule.onNodeWithText("Synthetic old message").assertIsDisplayed().fetchSemanticsNode().boundsInWindow
        val new = composeRule.onNodeWithText("Synthetic new reply").assertIsDisplayed().fetchSemanticsNode().boundsInWindow
        assertTrue(old.bottom < new.top)
        composeRule.runOnIdle { assertEquals(1, refreshCalls) }
    }

    @Test fun latestMessageAndComposerRemainVisibleWhileTypingAboveSoftwareKeyboard() {
        history = ConversationThreadHistory.Loaded(
            listOf(message("latest", "Synthetic latest message")) +
                List(40) { index -> message("older-$index", "Synthetic older row $index") },
        )
        show()
        field().assertIsDisplayed().performTouchInput { click(center) }
        // Request the normal IME via the dedicated fixture Activity, not through device settings.
        composeRule.activityRule.scenario.onActivity { activity ->
            WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                .show(WindowInsetsCompat.Type.ime())
        }
        try {
            composeRule.waitUntil(timeoutMillis = 5_000) {
                val current = insets()
                current != null && current.isVisible(WindowInsetsCompat.Type.ime()) &&
                    current.getInsets(WindowInsetsCompat.Type.ime()).bottom > 0
            }
            field().performTextInput(" typed")
            composeRule.runOnIdle { assertTrue(draft.contains("typed")) }
            assertControlsInsideSafeWindow()
            text(R.string.conversation_thread_send).assertIsEnabled()
            val latest = composeRule.onNodeWithText("Synthetic latest message")
                .assertIsDisplayed().fetchSemanticsNode().boundsInWindow
            val keyboardInset = checkNotNull(insets()).getInsets(WindowInsetsCompat.Type.ime()).bottom
            val windowHeight = composeRule.runOnUiThread { composeRule.activity.window.decorView.height }
            assertTrue("Latest message must remain above the keyboard", latest.bottom <= windowHeight - keyboardInset + 1f)
            assertTrue("Latest message must remain above composer", latest.bottom <=
                field().fetchSemanticsNode().boundsInWindow.top + 1f)
        } finally {
            composeRule.activityRule.scenario.onActivity { activity ->
                WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                    .hide(WindowInsetsCompat.Type.ime())
            }
        }
    }
}
