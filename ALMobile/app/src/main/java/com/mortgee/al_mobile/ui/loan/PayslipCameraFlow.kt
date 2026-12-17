package com.mortgee.al_mobile.ui.loan

import android.content.ActivityNotFoundException
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.MainThread
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.navigation.compose.hiltViewModel
import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.ocr.PayslipPhotoAnalysisResult
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionState
import java.io.IOException
import kotlinx.coroutines.flow.StateFlow

enum class PayslipScanUiState {
    Idle,
    Reading,
    CameraError,
    AnalysisFailed,
}

class PayslipCameraFlow internal constructor(
    private val cameraViewModel: PayslipCameraViewModel,
    private val reviewViewModel: PayslipReviewViewModel,
    private val context: Context,
    private val launchCamera: (Uri) -> Unit,
    private val currentSessionState: State<SessionState.Authenticated?>,
    private val cameraErrorOwnerState: MutableState<SessionKey?>,
) {
    internal val reviewState: StateFlow<PayslipReviewState>
        get() = reviewViewModel.state

    internal val cameraErrorOwner: SessionKey?
        get() = cameraErrorOwnerState.value

    internal fun startScan(key: SessionKey) {
        val activeSession = currentSessionState.value
        if (activeSession == null || activeSession.role != BackendRole.BORROWER || activeSession.key != key) {
            return
        }
        val currentReview = reviewViewModel.state.value
        if (currentReview is PayslipReviewState.Reading && currentReview.owner == key) {
            return
        }
        if (cameraErrorOwnerState.value == key) {
            cameraErrorOwnerState.value = null
        }
        reviewViewModel.dismiss(key)

        val uri = try {
            cameraViewModel.startCapture(key, context)
        } catch (_: IOException) {
            cameraErrorOwnerState.value = key
            return
        } catch (_: SecurityException) {
            cameraErrorOwnerState.value = key
            return
        } ?: return

        try {
            launchCamera(uri)
        } catch (_: ActivityNotFoundException) {
            cameraViewModel.finishCapture(false)
            cameraErrorOwnerState.value = key
        } catch (_: SecurityException) {
            cameraViewModel.finishCapture(false)
            cameraErrorOwnerState.value = key
        } catch (_: IOException) {
            cameraViewModel.finishCapture(false)
            cameraErrorOwnerState.value = key
        }
    }

    @MainThread
    internal fun consumeReady(
        key: SessionKey,
        expectedReady: PayslipReviewState.Ready,
    ): PayslipPhotoAnalysisResult? {
        val activeSession = currentSessionState.value
        if (activeSession == null || activeSession.role != BackendRole.BORROWER || activeSession.key != key) {
            return null
        }
        val consumed = reviewViewModel.consumeReady(key, expectedReady) ?: return null
        if (cameraErrorOwnerState.value == key) {
            cameraErrorOwnerState.value = null
        }
        return consumed
    }

    internal fun abandon(key: SessionKey) {
        if (cameraErrorOwnerState.value == key) {
            cameraErrorOwnerState.value = null
        }
        cameraViewModel.abandonCapture(key)
        reviewViewModel.dismiss(key)
    }
}

@Composable
fun rememberPayslipCameraFlow(
    authenticatedState: SessionState.Authenticated?,
): PayslipCameraFlow {
    val context = LocalContext.current
    val cameraViewModel: PayslipCameraViewModel = hiltViewModel()
    val reviewViewModel: PayslipReviewViewModel = hiltViewModel()
    val currentAuthenticatedState = rememberUpdatedState(authenticatedState)
    val cameraErrorOwnerState = remember { mutableStateOf<SessionKey?>(null) }

    val takePictureLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture(),
    ) { taken ->
        val capture = cameraViewModel.finishCapture(taken) ?: return@rememberLauncherForActivityResult
        val activeSession = currentAuthenticatedState.value
        if (activeSession != null && activeSession.role == BackendRole.BORROWER) {
            if (cameraErrorOwnerState.value == activeSession.key) {
                cameraErrorOwnerState.value = null
            }
            reviewViewModel.submitCapture(activeSession.key, capture)
        } else {
            capture.discard()
        }
    }

    return remember(cameraViewModel, reviewViewModel, takePictureLauncher, context) {
        PayslipCameraFlow(
            cameraViewModel = cameraViewModel,
            reviewViewModel = reviewViewModel,
            context = context,
            launchCamera = { uri -> takePictureLauncher.launch(uri) },
            currentSessionState = currentAuthenticatedState,
            cameraErrorOwnerState = cameraErrorOwnerState,
        )
    }
}
