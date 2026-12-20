package com.mortgee.al_mobile.ui.valuation

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mortgee.al_mobile.R
import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PropertyValuationRouteTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @After
    fun tearDown() {
        testScope.cancel()
    }

    @Test
    fun blankForm_backNavigatesImmediatelyWithoutDiscardDialog() {
        val owner = SessionKey(uid = "borrower-1", generation = 1L)
        val sessions = MutableStateFlow<SessionState>(authenticatedBorrower(owner))
        val controller = PropertyValuationController(
            testScope,
            sessions,
        ) { _, _ ->
            error("Estimate should not be invoked during blank back test")
        }
        var backCount = 0

        composeRule.setContent {
            PropertyValuationRouteContent(
                expectedOwner = owner,
                sessions = sessions,
                controller = controller,
                onBack = { backCount += 1 },
            )
        }

        val context = ApplicationProvider.getApplicationContext<Context>()
        composeRule.onNodeWithTag("valuation_back").performScrollTo().performClick()

        composeRule.runOnIdle {
            assertEquals(1, backCount)
        }
        composeRule
            .onNodeWithText(context.getString(R.string.property_valuation_discard_title))
            .assertDoesNotExist()
    }

    @Test
    fun dirtyForm_backShowsDialog_stayPreservesDraft_leaveClosesAndCallsOnBackOnce() {
        val owner = SessionKey(uid = "borrower-1", generation = 1L)
        val sessions = MutableStateFlow<SessionState>(authenticatedBorrower(owner))
        val controller = PropertyValuationController(
            testScope,
            sessions,
        ) { _, _ ->
            error("Estimate should not be invoked during dirty back test")
        }
        var backCount = 0

        composeRule.setContent {
            PropertyValuationRouteContent(
                expectedOwner = owner,
                sessions = sessions,
                controller = controller,
                onBack = { backCount += 1 },
            )
        }

        val context = ApplicationProvider.getApplicationContext<Context>()
        val discardTitle = context.getString(R.string.property_valuation_discard_title)
        val stayLabel = context.getString(R.string.property_valuation_discard_stay)
        val leaveLabel = context.getString(R.string.property_valuation_discard_leave)

        composeRule.onNodeWithTag("valuation_county").performScrollTo().performClick()
        composeRule.onNodeWithTag("valuation_search").performTextInput("kilkenny")
        composeRule.onNodeWithTag("valuation_option_Kilkenny").performClick()
        composeRule.onNodeWithTag("valuation_floor_area").performScrollTo().performTextInput("120.5")
        composeRule.onNodeWithTag("valuation_back").performScrollTo().performClick()

        composeRule.onNodeWithText(discardTitle).assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals(0, backCount)
        }

        composeRule.onNodeWithText(stayLabel).performClick()
        composeRule.onNodeWithText(discardTitle).assertDoesNotExist()
        composeRule.onNodeWithTag("valuation_county").assertTextContains("Kilkenny")
        composeRule.onNodeWithTag("valuation_floor_area").assertTextContains("120.5")
        composeRule.runOnIdle {
            assertEquals(0, backCount)
        }

        composeRule.onNodeWithTag("valuation_back").performScrollTo().performClick()
        composeRule.onNodeWithText(discardTitle).assertIsDisplayed()
        composeRule.onNodeWithText(leaveLabel).performClick()

        composeRule.runOnIdle {
            assertEquals(1, backCount)
        }
        composeRule.onNodeWithText(discardTitle).assertDoesNotExist()
    }

    @Test
    fun ownerMismatch_hidesFormAndPreviousState_dismissesDialog_andDoesNotCallOnBack() {
        val originalOwner = SessionKey(uid = "borrower-1", generation = 1L)
        val replacementOwner = SessionKey(uid = "borrower-2", generation = 2L)
        val sessions = MutableStateFlow<SessionState>(authenticatedBorrower(originalOwner))
        val controller = PropertyValuationController(
            testScope,
            sessions,
        ) { _, _ ->
            error("Estimate should not be invoked during owner mismatch test")
        }
        var backCount = 0

        composeRule.setContent {
            PropertyValuationRouteContent(
                expectedOwner = originalOwner,
                sessions = sessions,
                controller = controller,
                onBack = { backCount += 1 },
            )
        }

        val context = ApplicationProvider.getApplicationContext<Context>()
        val discardTitle = context.getString(R.string.property_valuation_discard_title)

        composeRule.onNodeWithTag("valuation_county").performScrollTo().performClick()
        composeRule.onNodeWithTag("valuation_search").performTextInput("kilkenny")
        composeRule.onNodeWithTag("valuation_option_Kilkenny").performClick()
        composeRule.onNodeWithTag("valuation_floor_area").performScrollTo().performTextInput("120.5")
        composeRule.onNodeWithTag("valuation_back").performScrollTo().performClick()
        composeRule.onNodeWithText(discardTitle).assertIsDisplayed()

        sessions.value = authenticatedBorrower(replacementOwner)

        composeRule.onNodeWithTag("valuation_sign_in_message").assertIsDisplayed()
        composeRule.onNodeWithTag("valuation_county").assertDoesNotExist()
        composeRule.onNodeWithTag("valuation_floor_area").assertDoesNotExist()
        composeRule.onNodeWithText(discardTitle).assertDoesNotExist()
        composeRule.runOnIdle {
            assertEquals(0, backCount)
        }
    }

    @Test
    fun sameUidNewGeneration_hidesFormAndDoesNotInvokeOnBack() {
        val originalOwner = SessionKey(uid = "borrower-1", generation = 1L)
        val nextGenerationOwner = SessionKey(uid = "borrower-1", generation = 2L)
        val sessions = MutableStateFlow<SessionState>(authenticatedBorrower(originalOwner))
        val controller = PropertyValuationController(
            testScope,
            sessions,
        ) { _, _ ->
            error("Estimate should not be invoked during generation mismatch test")
        }
        var backCount = 0

        composeRule.setContent {
            PropertyValuationRouteContent(
                expectedOwner = originalOwner,
                sessions = sessions,
                controller = controller,
                onBack = { backCount += 1 },
            )
        }

        composeRule.onNodeWithTag("valuation_county").performScrollTo().performClick()
        composeRule.onNodeWithTag("valuation_search").performTextInput("kilkenny")
        composeRule.onNodeWithTag("valuation_option_Kilkenny").performClick()
        sessions.value = authenticatedBorrower(nextGenerationOwner)

        composeRule.onNodeWithTag("valuation_sign_in_message").assertIsDisplayed()
        composeRule.onNodeWithTag("valuation_county").assertDoesNotExist()
        composeRule.runOnIdle {
            assertEquals(0, backCount)
        }
    }

    private fun authenticatedBorrower(owner: SessionKey): SessionState.Authenticated =
        SessionState.Authenticated(
            key = owner,
            uid = owner.uid,
            email = "${owner.uid}@example.test",
            role = BackendRole.BORROWER,
        )
}
