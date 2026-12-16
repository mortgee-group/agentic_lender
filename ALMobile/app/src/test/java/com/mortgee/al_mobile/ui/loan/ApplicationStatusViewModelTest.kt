package com.mortgee.al_mobile.ui.loan

import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.network.ApplicationStatusDto
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ApplicationStatusViewModelTest {
    private val testDispatcher = StandardTestDispatcher()
    private val first = SessionKey("borrower-a", 1L)
    private val next = SessionKey(first.uid, 2L)
    private val sessions = MutableStateFlow<SessionState>(authenticated(first))
    private val rows = listOf(ApplicationStatusDto("application-001", "SUBMITTED"))
    private val calls = mutableListOf<SessionKey>()
    private val response = CompletableDeferred<Result<List<ApplicationStatusDto>>>()

    private fun authenticated(key: SessionKey) = SessionState.Authenticated(
        key = key,
        uid = key.uid,
        email = "borrower@example.com",
        role = BackendRole.BORROWER,
    )

    private fun viewModel() = ApplicationStatusViewModel(
        fetch = { key ->
            calls.add(key)
            response.await()
        },
        sessions = sessions,
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun lateSuccessCannotReplaceNewGeneration() = runTest(testDispatcher) {
        val secondResponse = CompletableDeferred<Result<List<ApplicationStatusDto>>>()
        val vm = ApplicationStatusViewModel(
            fetch = { key ->
                calls.add(key)
                if (key == first) response.await() else secondResponse.await()
            },
            sessions = sessions,
        )
        vm.load(first)
        runCurrent()
        assertEquals(listOf(first), calls)

        sessions.value = authenticated(next)
        vm.load(next)
        runCurrent()
        assertEquals(ApplicationStatusUiState.Loading(next), vm.state.value)
        assertEquals(listOf(first, next), calls)
        response.complete(Result.success(rows))
        runCurrent()
        assertEquals(ApplicationStatusUiState.Loading(next), vm.state.value)
        secondResponse.complete(Result.success(emptyList()))
        runCurrent()
        assertEquals(ApplicationStatusUiState.Loaded(next, emptyList()), vm.state.value)
    }

    @Test
    fun staleSuccessAfterSessionChangeLeavesStateIdle() = runTest(testDispatcher) {
        val vm = viewModel()
        vm.load(first)
        runCurrent()
        assertEquals(listOf(first), calls)
        sessions.value = authenticated(SessionKey("borrower-b", 2L))
        runCurrent()
        assertEquals(ApplicationStatusUiState.Idle, vm.state.value)
        response.complete(Result.success(rows))
        runCurrent()
        assertEquals(ApplicationStatusUiState.Idle, vm.state.value)
    }

    @Test
    fun duplicateLoadMakesOneCall() = runTest(testDispatcher) {
        val vm = viewModel()
        vm.load(first)
        assertEquals(ApplicationStatusUiState.Loading(first), vm.state.value)
        vm.load(first)
        runCurrent()
        vm.load(first)
        runCurrent()
        assertEquals(listOf(first), calls)
        response.complete(Result.success(emptyList()))
        runCurrent()
        assertEquals(ApplicationStatusUiState.Loaded(first, emptyList()), vm.state.value)
    }

    @Test
    fun currentBorrowerReceivesRowsUntilSignOut() = runTest(testDispatcher) {
        val vm = viewModel()
        vm.load(first)
        runCurrent()
        response.complete(Result.success(rows))
        runCurrent()
        assertEquals(ApplicationStatusUiState.Loaded(first, rows), vm.state.value)
        sessions.value = SessionState.SignedOut
        runCurrent()
        assertEquals(ApplicationStatusUiState.Idle, vm.state.value)
    }

    @Test
    fun onlyCurrentBorrowerCanFetch() = runTest(testDispatcher) {
        val vm = viewModel()
        vm.load(next)
        runCurrent()
        sessions.value = authenticated(first).copy(role = BackendRole.BROKER)
        vm.load(first)
        runCurrent()
        sessions.value = SessionState.SignedOut
        vm.load(first)
        runCurrent()
        assertEquals(emptyList<SessionKey>(), calls)
        assertEquals(ApplicationStatusUiState.Idle, vm.state.value)
    }

    @Test
    fun currentFailurePublishesFailed() = runTest(testDispatcher) {
        val vm = viewModel()
        vm.load(first)
        response.complete(Result.failure(IllegalStateException()))
        runCurrent()
        assertEquals(ApplicationStatusUiState.Failed(first), vm.state.value)
    }

    @Test
    fun reopeningRetainedScreenKeepsRowsWithoutAnotherFetch() = runTest(testDispatcher) {
        val vm = viewModel()
        vm.open(first)
        response.complete(Result.success(rows))
        runCurrent()
        assertEquals(ApplicationStatusUiState.Loaded(first, rows), vm.state.value)

        vm.open(first)
        runCurrent()
        assertEquals(listOf(first), calls)
        assertEquals(first, vm.openOwner.value)
        assertEquals(ApplicationStatusUiState.Loaded(first, rows), vm.state.value)
    }

    @Test
    fun onlyOwningKeyCanOpenAndCloseLoadedScreen() = runTest(testDispatcher) {
        val vm = viewModel()
        vm.open(next)
        assertNull(vm.openOwner.value)
        vm.open(first)
        response.complete(Result.success(rows))
        runCurrent()
        vm.close(next)
        assertEquals(first, vm.openOwner.value)
        assertEquals(ApplicationStatusUiState.Loaded(first, rows), vm.state.value)

        vm.close(first)
        assertNull(vm.openOwner.value)
        assertEquals(ApplicationStatusUiState.Idle, vm.state.value)
    }

    @Test
    fun signOutClearsScreenAndRows() = runTest(testDispatcher) {
        val vm = viewModel()
        vm.open(first)
        response.complete(Result.success(rows))
        runCurrent()
        assertEquals(first, vm.openOwner.value)

        sessions.value = SessionState.SignedOut
        runCurrent()
        assertNull(vm.openOwner.value)
        assertEquals(ApplicationStatusUiState.Idle, vm.state.value)
    }

    @Test
    fun lateReplyCannotReopenClosedScreenOrPublishRows() = runTest(testDispatcher) {
        val vm = viewModel()
        vm.open(first)
        runCurrent()
        assertEquals(listOf(first), calls)
        vm.close(first)
        response.complete(Result.success(rows))
        runCurrent()
        assertNull(vm.openOwner.value)
        assertEquals(ApplicationStatusUiState.Idle, vm.state.value)
    }

    @Test
    fun previousReplyCannotReplaceNewLoadForSameKey() = runTest(testDispatcher) {
        val fresh = CompletableDeferred<Result<List<ApplicationStatusDto>>>()
        val vm = ApplicationStatusViewModel(
            fetch = { key ->
                calls.add(key)
                if (calls.size == 1) response.await() else fresh.await()
            },
            sessions = sessions,
        )
        vm.open(first)
        runCurrent()
        vm.close(first)
        vm.open(first)
        runCurrent()
        assertEquals(listOf(first, first), calls)

        response.complete(Result.success(rows))
        runCurrent()
        assertEquals(first, vm.openOwner.value)
        assertEquals(ApplicationStatusUiState.Loading(first), vm.state.value)
        fresh.complete(Result.success(emptyList()))
        runCurrent()
        assertEquals(ApplicationStatusUiState.Loaded(first, emptyList()), vm.state.value)
    }
}
