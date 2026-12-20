package com.mortgee.al_mobile.ui.support

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mortgee.al_mobile.R
import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.repository.SupportSubmitResult
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionState
import com.mortgee.al_mobile.ui.theme.ALMobileTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SupportRouteTest {
    @get:Rule
    val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val key = SessionKey("synthetic", 1)
    private val session = SessionState.Authenticated(key, key.uid, "a@example.invalid", BackendRole.BORROWER)
    private val sessions = MutableStateFlow<SessionState>(session)
    private var visible by mutableStateOf(true)
    private var sends = 0
    private var exits = 0

    private fun show() {
        compose.setContent {
            val vm = viewModel {
                SupportViewModel(sessions) { _, _ ->
                    sends++
                    SupportSubmitResult.Unknown
                }.apply { edit(key, state.value, "Example", "Synthetic message") }
            }
            ALMobileTheme(dynamicColor = false) {
                if (visible) {
                    SupportRoute(key, onBack = { exits++; visible = false }, viewModel = vm)
                }
            }
        }
    }

    private fun back() = compose.onNodeWithContentDescription(context.getString(R.string.support_back)).performClick()
    private fun text(id: Int) = compose.onNodeWithText(context.getString(id))

    @Test
    fun keepEditingThenDiscardExitsWithoutSending() {
        show()
        back()
        text(R.string.support_keep_editing).performClick()
        compose.onNodeWithText("Synthetic message").assertExists()
        back()
        text(R.string.support_discard_leave).performClick()
        compose.runOnIdle {
            assertEquals(1, exits)
            assertEquals(0, sends)
        }
    }

    @Test
    fun unconfirmedRequestRemainsLockedAfterLeavingAndReopening() {
        show()
        text(R.string.support_submit).performScrollTo().performClick()
        text(R.string.support_unknown).assertExists()
        back()
        compose.runOnIdle { visible = true }
        text(R.string.support_unknown).assertExists()
        text(R.string.support_submit).assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(1, sends)
            assertEquals(1, exits)
        }
    }

    @Test
    fun newGenerationHidesPriorDraftAndClosesDiscardDialog() {
        show()
        back()
        text(R.string.support_discard_title).assertIsDisplayed()
        compose.runOnIdle { sessions.value = session.copy(key = key.copy(generation = 2)) }
        text(R.string.support_discard_title).assertDoesNotExist()
        text(R.string.support_unavailable).assertIsDisplayed()
        compose.onNodeWithText("Synthetic message").assertDoesNotExist()
        text(R.string.support_submit).assertDoesNotExist()
    }
}
