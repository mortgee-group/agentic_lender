package com.mortgee.al_mobile.ui.messaging

import androidx.annotation.MainThread
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mortgee.al_mobile.data.network.ConversationType
import com.mortgee.al_mobile.data.repository.ConversationStartOutcome
import com.mortgee.al_mobile.data.repository.ConversationStartRepository
import com.mortgee.al_mobile.data.session.SessionKey
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

sealed interface StartStatus {
    data object Idle : StartStatus
    data object Starting : StartStatus
    data object Unconfirmed : StartStatus
    data object InvalidApplicationId : StartStatus
    data object TokenUnavailable : StartStatus
    data class Denied(val code: Int) : StartStatus
    data class Rejected(val code: Int) : StartStatus
    data class Confirmed(val routeId: Long) : StartStatus
}

data class ConversationStartUiState(
    val key: SessionKey? = null,
    val appId: String? = null,
    val unresolvedTypes: Set<ConversationType> = emptySet(),
    val chosenType: ConversationType? = null,
    val status: StartStatus = StartStatus.Idle,
) {
    override fun toString() = "ConversationStartUiState(status=${status.javaClass.simpleName})"
}

/**
 * Keep above individual routes and forward session changes even while closed.
 * Duplicate protection lasts for this holder's active session only.
 */
@HiltViewModel
class ConversationStartViewModel internal constructor(
    private val submit: suspend (SessionKey, String, ConversationType) -> ConversationStartOutcome,
) : ViewModel() {
    @Inject
    constructor(repository: ConversationStartRepository) : this(repository::start)

    private val mutableState = MutableStateFlow(ConversationStartUiState())
    val state: StateFlow<ConversationStartUiState> = mutableState.asStateFlow()

    private data class Marker(val appId: String, val type: ConversationType) {
        override fun toString() = "Marker(redacted)"
    }

    private val unresolved = mutableSetOf<Marker>()
    private var activeKey: SessionKey? = null
    private var request: Job? = null
    private var lastRouteId = 0L
    private var pendingConversationId: String? = null

    /** Close with open(activeKey, null). Sign out with open(null, null). */
    @MainThread
    fun open(key: SessionKey?, appId: String?) {
        val session = key?.takeIf { it.uid.isNotBlank() }
        if (session != activeKey) {
            activeKey = session
            unresolved.clear()
        }
        val next = if (session == null || appId.isNullOrBlank()) {
            ConversationStartUiState()
        } else {
            val locked = unresolved.filter { it.appId == appId }.map { it.type }.toSet()
            ConversationStartUiState(session, appId, locked)
        }
        val current = state.value
        if (current.key == next.key && current.appId == next.appId) return

        val old = request
        request = null
        pendingConversationId = null
        mutableState.value = next
        old?.cancel()
    }

    /**
     * Call once per explicit contact selection. Supply only types from the verified contacts
     * GET for exactly [expectedKey] and [expectedAppId], captured with that result.
     * Never substitute the latest scope or derive a type from a role.
     */
    @MainThread
    fun activate(
        expectedKey: SessionKey,
        expectedAppId: String,
        verifiedAllowedTypes: Collection<ConversationType>,
        chosenType: ConversationType,
    ) {
        val current = state.value
        if (current.key != expectedKey || current.appId != expectedAppId ||
            request != null || pendingConversationId != null || chosenType !in verifiedAllowedTypes
        ) return

        // Repository dispatch is opaque. Keep the marker until a definitive current result.
        val marker = Marker(expectedAppId, chosenType)
        if (!unresolved.add(marker)) {
            mutableState.value = current.copy(chosenType = chosenType, status = StartStatus.Unconfirmed)
            return
        }
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val result = try {
                submit(expectedKey, expectedAppId, chosenType)
            } catch (cancelled: CancellationException) {
                finish(expectedKey, marker, ConversationStartOutcome.Unconfirmed)
                throw cancelled
            } catch (_: Exception) {
                ConversationStartOutcome.Unconfirmed
            }
            finish(expectedKey, marker, if (isActive) result else ConversationStartOutcome.Unconfirmed)
        }
        request = job
        mutableState.value = current.copy(chosenType = chosenType, status = StartStatus.Starting)
        job.start()
    }

    private suspend fun finish(key: SessionKey, marker: Marker, result: ConversationStartOutcome) {
        val current = state.value
        if (request !== coroutineContext[Job] || current.key != key ||
            current.appId != marker.appId || current.chosenType != marker.type
        ) return
        request = null
        val status = when (result) {
            ConversationStartOutcome.NoActiveSession, ConversationStartOutcome.StaleSession -> {
                unresolved.remove(marker)
                return open(key, null)
            }
            ConversationStartOutcome.InvalidApplicationId -> StartStatus.InvalidApplicationId
            ConversationStartOutcome.TokenUnavailable -> StartStatus.TokenUnavailable
            is ConversationStartOutcome.Denied -> StartStatus.Denied(result.code)
            is ConversationStartOutcome.Rejected -> StartStatus.Rejected(result.code)
            ConversationStartOutcome.Unconfirmed -> StartStatus.Unconfirmed
            is ConversationStartOutcome.Confirmed -> {
                // The repository verifies the echoed application and type before returning Confirmed.
                if (Regex("[A-Za-z0-9_-]+").matches(result.conversationId)) {
                    pendingConversationId = result.conversationId
                    StartStatus.Confirmed(++lastRouteId)
                } else {
                    StartStatus.Unconfirmed
                }
            }
        }
        if (status != StartStatus.Unconfirmed) unresolved.remove(marker)
        val locked = if (status == StartStatus.Unconfirmed) {
            current.unresolvedTypes + marker.type
        } else current.unresolvedTypes
        mutableState.value = current.copy(status = status, unresolvedTypes = locked)
    }

    /** Return the server conversation ID only once, without placing it in replayable state. */
    @MainThread
    fun consumeRoute(
        expectedKey: SessionKey,
        expectedAppId: String,
        chosenType: ConversationType,
        routeId: Long,
    ): String? {
        val current = state.value
        if (current.key != expectedKey || current.appId != expectedAppId ||
            current.chosenType != chosenType || current.status != StartStatus.Confirmed(routeId)
        ) return null
        val id = pendingConversationId ?: return null
        pendingConversationId = null
        mutableState.value = current.copy(chosenType = null, status = StartStatus.Idle)
        return id
    }
}
