package com.mortgee.al_mobile.ui.note

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.repository.MortgageNoteStatus
import com.mortgee.al_mobile.data.repository.TokenizationReadOutcome
import com.mortgee.al_mobile.data.repository.TokenizationReadScope
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionState
import com.mortgee.al_mobile.ui.theme.ALMobileTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TokenizationNoteRouteTest {
    @get:Rule val composeRule = createComposeRule()
    private val key = SessionKey("fixture", 1)
    private val expected = TokenizationReadScope(key, "fixture_app")
    private val routeToken = Any()
    private val sessions = MutableStateFlow<SessionState>(
        SessionState.Authenticated(key, key.uid, "fixture@example.invalid", BackendRole.BORROWER))
    private val coroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var trusted by mutableStateOf(true)
    private var reads = 0
    private var backs = 0
    private lateinit var controller: TokenizationNoteRouteController

    @After fun cleanup() { coroutineScope.cancel() }

    private fun show() {
        composeRule.setContent {
            val owner = androidx.compose.runtime.remember {
                TokenizationNoteOwner(sessions, coroutineScope) { scope, current ->
                    assertTrue(current(scope))
                    assertEquals(expected, scope)
                    reads++
                    TokenizationReadOutcome.Current(scope,
                        if (reads == 1) MortgageNoteStatus.PENDING else MortgageNoteStatus.COMPLETED_STORED)
                }
            }
            val route = androidx.compose.runtime.remember {
                TokenizationNoteRouteController(owner, sessions, coroutineScope)
            }
            controller = route
            ALMobileTheme(dynamicColor = false) {
                TokenizationNoteRouteContent(expected, routeToken, { trusted && it == expected },
                    route, onBack = { backs++ })
            }
        }
        // Wait for the newly launched activity to attach its Compose hierarchy.
        // Missing roots still fail by timeout; all later assertions remain strict.
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodes(isRoot()).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
        composeRule.waitForIdle()
    }

    @Test fun authorizedEntrySingleReadManualRefreshAndBackWithoutMutation() {
        show()
        composeRule.onNodeWithText("Tokenization pending").assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(1, reads) }
        composeRule.onNodeWithText("Refresh note status").performScrollTo().performClick()
        composeRule.onNodeWithText("Completed note record").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("does not independently verify the blockchain", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Back").performScrollTo().performClick()
        composeRule.runOnIdle {
            assertEquals(1, backs); assertEquals(2, reads); assertNull(controller.owner.state.value.selection)
        }
    }

    @Test fun unauthorizedEntryNeverReadsAndBackStillAvailable() {
        trusted = false
        show()
        composeRule.onNodeWithText("Note status unavailable.").assertIsDisplayed()
        composeRule.onNodeWithText("Refresh note status").assertDoesNotExist()
        composeRule.onNodeWithText("Back").performClick()
        composeRule.runOnIdle {
            assertEquals(0, reads)
            assertEquals(1, backs)
            assertNull(controller.owner.state.value.selection)
        }
    }

    @Test fun authorizationLossHidesOldRecordAndRetiresSelection() {
        show()
        composeRule.onNodeWithText("Tokenization pending").assertIsDisplayed()
        composeRule.runOnIdle { trusted = false }
        composeRule.onNodeWithText("Note status unavailable.").assertIsDisplayed()
        composeRule.onNodeWithText("Tokenization pending").assertDoesNotExist()
        composeRule.onNodeWithText("Refresh note status").assertDoesNotExist()
        composeRule.runOnIdle { assertNull(controller.owner.state.value.selection); assertEquals(1, reads) }
    }
}
