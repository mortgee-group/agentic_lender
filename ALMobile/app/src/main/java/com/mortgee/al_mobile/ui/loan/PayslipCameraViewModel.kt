package com.mortgee.al_mobile.ui.loan

import android.content.Context
import android.net.Uri
import androidx.annotation.MainThread
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.ocr.PayslipCapture
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionOwner
import com.mortgee.al_mobile.data.session.SessionState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

@HiltViewModel
class PayslipCameraViewModel internal constructor(
    private val sessions: StateFlow<SessionState>,
) : ViewModel() {

    @Inject
    constructor(
        owner: SessionOwner,
    ) : this(owner.sessionState)

    private data class PendingCapture(
        val owner: SessionKey,
        val target: PayslipCapture?,
    )

    private var pendingCapture: PendingCapture? = null

    init {
        viewModelScope.launch {
            sessions.collect {
                discardStaleTarget()
            }
        }
    }

    @MainThread
    fun startCapture(key: SessionKey, context: Context): Uri? {
        discardStaleTarget()
        if (pendingCapture != null || !isCurrent(key)) {
            return null
        }
        val appContext = context.applicationContext ?: context
        val capture = PayslipCapture.create(appContext)
        pendingCapture = PendingCapture(owner = key, target = capture)
        return capture.uri
    }

    @MainThread
    fun finishCapture(taken: Boolean): PayslipCapture? {
        val pending = pendingCapture ?: return null
        pendingCapture = null
        val target = pending.target ?: return null
        if (taken && isCurrent(pending.owner) && target.file.isFile) {
            return target
        }
        target.discard()
        return null
    }

    @MainThread
    fun abandonCapture(key: SessionKey) {
        discardStaleTarget()
        val pending = pendingCapture ?: return
        if (pending.owner != key) {
            return
        }
        pending.target?.discard()
        pendingCapture = pending.copy(target = null)
    }

    override fun onCleared() {
        pendingCapture?.target?.discard()
        pendingCapture = null
        super.onCleared()
    }

    private fun discardStaleTarget() {
        val pending = pendingCapture ?: return
        if (pending.target != null && !isCurrent(pending.owner)) {
            pending.target.discard()
            pendingCapture = pending.copy(target = null)
        }
    }

    private fun isCurrent(key: SessionKey?): Boolean {
        val current = sessions.value as? SessionState.Authenticated ?: return false
        return key != null && current.role == BackendRole.BORROWER && current.key == key
    }
}
