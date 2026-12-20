package com.mortgee.al_mobile.ui.support

import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.network.SupportRequestCreateDto
import com.mortgee.al_mobile.data.network.SupportRequestReceiptDto
import com.mortgee.al_mobile.data.repository.SupportFeedbackRepository
import com.mortgee.al_mobile.data.repository.SupportSubmitResult
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionOwner
import com.mortgee.al_mobile.data.session.SessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal sealed interface SupportStatus {
    data object Unavailable : SupportStatus
    data object Editing : SupportStatus
    class FieldErrors(val subject: Boolean, val message: Boolean) : SupportStatus
    data object Sending : SupportStatus
    data object NotSent : SupportStatus
    data object Invalid : SupportStatus
    data object Denied : SupportStatus
    data object Unknown : SupportStatus
    // A recorded request is not evidence that a staff member received it.
    class Submitted(val receipt: SupportRequestReceiptDto) : SupportStatus
}

/** Identity is intentional. A confirmation for an earlier draft cannot discard a later one. */
internal class SupportDraft(
    val owner: SessionKey?,
    val subject: String = "",
    val message: String = "",
    val status: SupportStatus = if (owner == null) SupportStatus.Unavailable else SupportStatus.Editing,
) {
    val dirty get() = subject.isNotEmpty() || message.isNotEmpty()
    val locked get() = status == SupportStatus.Sending || status == SupportStatus.Unknown
}

/** Retain one instance in the session owner's scope, including while the form is offscreen. */
internal class SupportSubmitController internal constructor(
    private val sessions: StateFlow<SessionState>,
    private val scope: CoroutineScope,
    private val submitRequest: suspend (SessionKey, SupportRequestCreateDto) -> SupportSubmitResult,
) {
    constructor(owner: SessionOwner, scope: CoroutineScope, repository: SupportFeedbackRepository) :
        this(owner.sessionState, scope, repository::submit)

    private val current = MutableStateFlow(SupportDraft(activeOwner()))
    val state = current.asStateFlow()
    private var pending: Job? = null

    init {
        scope.launch { sessions.collect { syncOwner() } }
    }

    private fun activeOwner(): SessionKey? {
        val session = sessions.value as? SessionState.Authenticated ?: return null
        return session.key.takeIf {
            session.role == BackendRole.BORROWER && it.uid.isNotBlank() &&
                it.uid == session.uid && it.generation > 0
        }
    }

    @Synchronized
    private fun syncOwner(): SupportDraft {
        val owner = activeOwner()
        if (current.value.owner != owner) {
            val obsolete = pending
            pending = null
            current.value = SupportDraft(owner)
            obsolete?.cancel()
        }
        return current.value
    }

    @Synchronized
    fun edit(snapshot: SupportDraft, subject: String, message: String) {
        if (syncOwner() !== snapshot || snapshot.owner == null || snapshot.locked || !scope.isActive) return
        if (subject != snapshot.subject || message != snapshot.message) {
            current.value = SupportDraft(snapshot.owner, subject, message)
        }
    }

    @Synchronized
    fun discard(snapshot: SupportDraft) {
        if (syncOwner() !== snapshot || !snapshot.dirty || snapshot.locked || !scope.isActive) return
        current.value = SupportDraft(snapshot.owner)
    }

    private fun String.invalid(limit: Int): Boolean {
        val text = trim { it.isWhitespace() || it == '\u0085' }
        return text.codePointCount(0, text.length) !in 1..limit
    }

    fun submit(snapshot: SupportDraft) {
        val job = synchronized(this) {
            if (syncOwner() !== snapshot || pending != null || !scope.isActive) return
            val key = snapshot.owner ?: return
            if (snapshot.status != SupportStatus.Editing && snapshot.status != SupportStatus.NotSent) return
            val errors = SupportStatus.FieldErrors(snapshot.subject.invalid(120), snapshot.message.invalid(2000))
            if (errors.subject || errors.message) {
                current.value = SupportDraft(key, snapshot.subject, snapshot.message, errors)
                return
            }
            val request = SupportRequestCreateDto(snapshot.subject, snapshot.message)
            val attempt = SupportDraft(key, snapshot.subject, snapshot.message, SupportStatus.Sending)
            var dispatched = false
            val work = scope.launch(start = CoroutineStart.LAZY) {
                if (syncOwner() !== attempt) return@launch
                ensureActive()
                dispatched = true
                val result = try {
                    submitRequest(key, request)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    SupportSubmitResult.Unknown
                }
                ensureActive()
                val status = when (result) {
                    is SupportSubmitResult.Submitted -> if (result.owner == key) {
                        SupportStatus.Submitted(result.receipt)
                    } else SupportStatus.Unknown
                    SupportSubmitResult.Denied -> SupportStatus.Denied
                    SupportSubmitResult.Invalid -> SupportStatus.Invalid
                    SupportSubmitResult.Unknown, SupportSubmitResult.Stale -> SupportStatus.Unknown
                }
                finish(attempt, status)
            }
            pending = work
            current.value = attempt
            // Cancellation can happen before a lazy coroutine enters its body.
            work.invokeOnCompletion { cause ->
                if (cause != null) finish(attempt, if (dispatched) SupportStatus.Unknown else SupportStatus.NotSent)
            }
            work
        }
        job.start()
    }

    @Synchronized
    private fun finish(attempt: SupportDraft, status: SupportStatus) {
        if (syncOwner() !== attempt) return
        pending = null
        current.value = if (status is SupportStatus.Submitted) {
            SupportDraft(attempt.owner, status = status)
        } else {
            SupportDraft(attempt.owner, attempt.subject, attempt.message, status)
        }
    }
}
