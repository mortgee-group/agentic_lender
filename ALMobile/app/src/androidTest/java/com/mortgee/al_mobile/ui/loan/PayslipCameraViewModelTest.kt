package com.mortgee.al_mobile.ui.loan

import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.ocr.PayslipCapture
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionState
import java.io.File
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PayslipCameraViewModelTest {

    private val targetContext: Context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    private val captureDir: File
        get() = File(targetContext.cacheDir, "payslip_capture")

    @Test
    fun startAndFinishSuccess_transfersOwnedCapture_andConsumesSlot() {
        val borrowerA1 = SessionKey(uid = "borrower-a", generation = 1L)
        val sessions = MutableStateFlow<SessionState>(
            authenticatedSession(borrowerA1, BackendRole.BORROWER),
        )
        val store = ViewModelStore()
        var transferred: PayslipCapture? = null

        try {
            val viewModel = onMain { createViewModel(store, sessions) }

            val uri = onMain { viewModel.startCapture(borrowerA1, targetContext) }
            assertNotNull(uri)
            assertEquals(ContentResolver.SCHEME_CONTENT, uri!!.scheme)
            assertEquals("${targetContext.packageName}.payslip_capture", uri.authority)

            // Only one delegated TakePicture launch may be outstanding at a time.
            assertNull(onMain { viewModel.startCapture(borrowerA1, targetContext) })

            val payload = byteArrayOf(0x10, 0x20, 0x30, 0x40)
            targetContext.contentResolver.openOutputStream(uri).use { out ->
                assertNotNull(out)
                out!!.write(payload)
                out.flush()
            }

            transferred = onMain { viewModel.finishCapture(taken = true) }
            assertNotNull(transferred)
            assertEquals(uri, transferred!!.uri)
            assertTrue(transferred!!.file.isFile)
            assertArrayEquals(payload, transferred!!.file.readBytes())

            // Pending slot is consumed; a second finishCapture never exposes a stale target.
            assertNull(onMain { viewModel.finishCapture(taken = true) })

            // Clearing ViewModel after ownership transfer must not delete the caller-owned capture.
            onMain { store.clear() }
            assertTrue(transferred!!.file.isFile)

            assertTrue(transferred!!.discard())
            assertFalse(transferred!!.file.exists())
        } finally {
            transferred?.discard()
            onMain { store.clear() }
        }
    }

    @Test
    fun finishCaptureFalse_deletesOwnedFile_andAllowsFreshCapture() {
        val borrowerA1 = SessionKey(uid = "borrower-a", generation = 1L)
        val sessions = MutableStateFlow<SessionState>(
            authenticatedSession(borrowerA1, BackendRole.BORROWER),
        )
        val store = ViewModelStore()

        try {
            val viewModel = onMain { createViewModel(store, sessions) }

            val beforeFirst = snapshotCaptureFiles()
            val firstUri = onMain { viewModel.startCapture(borrowerA1, targetContext) }
            assertNotNull(firstUri)
            val firstFile = newlyCreatedFile(beforeFirst)
            assertTrue(firstFile.isFile)

            assertNull(onMain { viewModel.finishCapture(taken = false) })
            assertFalse(firstFile.exists())

            val beforeSecond = snapshotCaptureFiles()
            val secondUri = onMain { viewModel.startCapture(borrowerA1, targetContext) }
            assertNotNull(secondUri)
            assertNotEquals(firstUri, secondUri)
            val secondFile = newlyCreatedFile(beforeSecond)
            assertTrue(secondFile.isFile)

            assertNull(onMain { viewModel.finishCapture(taken = false) })
            assertFalse(secondFile.exists())
        } finally {
            onMain { store.clear() }
        }
    }

    @Test
    fun startCapture_rejectsNonBorrower_nonAuthenticated_andStaleKeys() {
        val borrowerA1 = SessionKey(uid = "borrower-a", generation = 1L)
        val borrowerA2 = SessionKey(uid = "borrower-a", generation = 2L)
        val brokerB1 = SessionKey(uid = "broker-b", generation = 1L)
        val underwriterC1 = SessionKey(uid = "underwriter-c", generation = 1L)

        val sessions = MutableStateFlow<SessionState>(SessionState.SignedOut)
        val store = ViewModelStore()

        try {
            val viewModel = onMain { createViewModel(store, sessions) }
            val before = snapshotCaptureFiles()

            assertNull(onMain { viewModel.startCapture(borrowerA1, targetContext) })

            onMain { sessions.value = SessionState.Establishing("attempt-1") }
            assertNull(onMain { viewModel.startCapture(borrowerA1, targetContext) })

            onMain { sessions.value = SessionState.Restoring("attempt-2") }
            assertNull(onMain { viewModel.startCapture(borrowerA1, targetContext) })

            onMain { sessions.value = authenticatedSession(brokerB1, BackendRole.BROKER) }
            assertNull(onMain { viewModel.startCapture(brokerB1, targetContext) })

            onMain { sessions.value = authenticatedSession(underwriterC1, BackendRole.UNDERWRITER) }
            assertNull(onMain { viewModel.startCapture(underwriterC1, targetContext) })

            onMain { sessions.value = authenticatedSession(borrowerA1, BackendRole.BORROWER) }
            assertNull(onMain { viewModel.startCapture(borrowerA2, targetContext) })
            assertNull(onMain { viewModel.startCapture(brokerB1, targetContext) })

            assertEquals(before, snapshotCaptureFiles())
        } finally {
            onMain { store.clear() }
        }
    }

    @Test
    fun accountSwitch_discardsFile_keepsTombstoneUntilLateResult_thenAllowsFreshCapture() {
        val borrowerA1 = SessionKey(uid = "borrower-a", generation = 1L)
        val borrowerB2 = SessionKey(uid = "borrower-b", generation = 2L)
        val sessions = MutableStateFlow<SessionState>(
            authenticatedSession(borrowerA1, BackendRole.BORROWER),
        )
        val store = ViewModelStore()
        var secondCapture: PayslipCapture? = null

        try {
            val viewModel = onMain { createViewModel(store, sessions) }

            val beforeFirst = snapshotCaptureFiles()
            val firstUri = onMain { viewModel.startCapture(borrowerA1, targetContext) }
            assertNotNull(firstUri)
            val firstFile = newlyCreatedFile(beforeFirst)
            assertTrue(firstFile.isFile)

            // Switch to a different borrower account while the camera launch is still outstanding.
            onMain { sessions.value = authenticatedSession(borrowerB2, BackendRole.BORROWER) }
            // Drain main looper to observe session-switch collector completion.
            onMain { }

            assertFalse(firstFile.exists())

            // Tombstone keeps the single pending launch occupied so a new launch cannot race it.
            assertNull(onMain { viewModel.startCapture(borrowerB2, targetContext) })

            // Late result from borrower A's launch consumes the tombstone and cannot attach to B.
            assertNull(onMain { viewModel.finishCapture(taken = true) })

            // After the old result is consumed, borrower B can start a fresh capture.
            val secondUri = onMain { viewModel.startCapture(borrowerB2, targetContext) }
            assertNotNull(secondUri)
            assertNotEquals(firstUri, secondUri)

            secondCapture = onMain { viewModel.finishCapture(taken = true) }
            assertNotNull(secondCapture)
            assertEquals(secondUri, secondCapture!!.uri)
            assertTrue(secondCapture!!.file.isFile)
            assertTrue(secondCapture!!.discard())
            assertFalse(secondCapture!!.file.exists())
        } finally {
            secondCapture?.discard()
            onMain { store.clear() }
        }
    }

    @Test
    fun sameUidNewGeneration_discardsFile_keepsTombstone_andBlocksLateAttachment() {
        val borrowerA1 = SessionKey(uid = "borrower-a", generation = 1L)
        val borrowerA2 = SessionKey(uid = "borrower-a", generation = 2L)
        val sessions = MutableStateFlow<SessionState>(
            authenticatedSession(borrowerA1, BackendRole.BORROWER),
        )
        val store = ViewModelStore()
        var freshCapture: PayslipCapture? = null

        try {
            val viewModel = onMain { createViewModel(store, sessions) }

            val beforeFirst = snapshotCaptureFiles()
            val firstUri = onMain { viewModel.startCapture(borrowerA1, targetContext) }
            assertNotNull(firstUri)
            val firstFile = newlyCreatedFile(beforeFirst)
            assertTrue(firstFile.isFile)

            onMain { sessions.value = authenticatedSession(borrowerA2, BackendRole.BORROWER) }
            onMain { }

            assertFalse(firstFile.exists())
            assertNull(onMain { viewModel.startCapture(borrowerA2, targetContext) })
            assertNull(onMain { viewModel.finishCapture(taken = true) })

            val secondUri = onMain { viewModel.startCapture(borrowerA2, targetContext) }
            assertNotNull(secondUri)
            freshCapture = onMain { viewModel.finishCapture(taken = true) }
            assertNotNull(freshCapture)
            assertTrue(freshCapture!!.discard())
            assertFalse(freshCapture!!.file.exists())
        } finally {
            freshCapture?.discard()
            onMain { store.clear() }
        }
    }

    @Test
    fun abandonCapture_discardsOwnTarget_keepsTombstone_ignoresWrongOwner_thenAllowsFreshCapture() {
        val borrowerA1 = SessionKey(uid = "borrower-a", generation = 1L)
        val borrowerB2 = SessionKey(uid = "borrower-b", generation = 2L)
        val sessions = MutableStateFlow<SessionState>(
            authenticatedSession(borrowerA1, BackendRole.BORROWER),
        )
        val store = ViewModelStore()
        var freshCapture: PayslipCapture? = null

        try {
            val viewModel = onMain { createViewModel(store, sessions) }

            val beforeFirst = snapshotCaptureFiles()
            val firstUri = onMain { viewModel.startCapture(borrowerA1, targetContext) }
            assertNotNull(firstUri)
            val firstFile = newlyCreatedFile(beforeFirst)
            assertTrue(firstFile.isFile)

            // A different session key cannot abandon borrower A1's pending capture.
            onMain { viewModel.abandonCapture(borrowerB2) }
            assertTrue(firstFile.isFile)

            // Current owner abandoning discards the file but keeps the tombstone pending.
            onMain { viewModel.abandonCapture(borrowerA1) }
            assertFalse(firstFile.exists())
            assertNull(onMain { viewModel.startCapture(borrowerA1, targetContext) })

            // Late activity result consumes the tombstone and returns null.
            assertNull(onMain { viewModel.finishCapture(taken = true) })

            // Fresh capture is now permitted.
            val secondUri = onMain { viewModel.startCapture(borrowerA1, targetContext) }
            assertNotNull(secondUri)
            freshCapture = onMain { viewModel.finishCapture(taken = true) }
            assertNotNull(freshCapture)
            assertEquals(secondUri, freshCapture!!.uri)
            assertTrue(freshCapture!!.discard())
            assertFalse(freshCapture!!.file.exists())
        } finally {
            freshCapture?.discard()
            onMain { store.clear() }
        }
    }

    @Test
    fun onCleared_discardsStillOwnedFile() {
        val borrowerA1 = SessionKey(uid = "borrower-a", generation = 1L)
        val sessions = MutableStateFlow<SessionState>(
            authenticatedSession(borrowerA1, BackendRole.BORROWER),
        )
        val store = ViewModelStore()

        try {
            val viewModel = onMain { createViewModel(store, sessions) }

            val before = snapshotCaptureFiles()
            val uri = onMain { viewModel.startCapture(borrowerA1, targetContext) }
            assertNotNull(uri)
            val ownedFile = newlyCreatedFile(before)
            assertTrue(ownedFile.isFile)

            onMain { store.clear() }
            assertFalse(ownedFile.exists())
        } finally {
            onMain { store.clear() }
        }
    }

    @Test
    fun startCapture_creationFailure_propagatesWithoutReservingSlot() {
        val borrowerA1 = SessionKey(uid = "borrower-a", generation = 1L)
        val sessions = MutableStateFlow<SessionState>(
            authenticatedSession(borrowerA1, BackendRole.BORROWER),
        )
        val store = ViewModelStore()
        val blockingFile = File.createTempFile("not-a-cache-dir-", ".tmp", targetContext.cacheDir)

        try {
            val viewModel = onMain { createViewModel(store, sessions) }
            val failingContext = object : ContextWrapper(targetContext) {
                override fun getApplicationContext(): Context = this
                override fun getCacheDir(): File = blockingFile
            }

            try {
                onMain { viewModel.startCapture(borrowerA1, failingContext) }
                fail("Expected IOException when payslip capture directory cannot be created")
            } catch (_: IOException) {
                // Expected.
            }

            // Slot must not be reserved after a creation failure.
            val uri = onMain { viewModel.startCapture(borrowerA1, targetContext) }
            assertNotNull(uri)
            assertNull(onMain { viewModel.finishCapture(taken = false) })
        } finally {
            blockingFile.delete()
            onMain { store.clear() }
        }
    }

    @Test
    fun finishCapture_whenTargetFileMissing_returnsNullAndConsumesSlot() {
        val borrowerA1 = SessionKey(uid = "borrower-a", generation = 1L)
        val sessions = MutableStateFlow<SessionState>(
            authenticatedSession(borrowerA1, BackendRole.BORROWER),
        )
        val store = ViewModelStore()

        try {
            val viewModel = onMain { createViewModel(store, sessions) }

            val before = snapshotCaptureFiles()
            val uri = onMain { viewModel.startCapture(borrowerA1, targetContext) }
            assertNotNull(uri)
            val createdFile = newlyCreatedFile(before)
            assertTrue(createdFile.delete())

            assertNull(onMain { viewModel.finishCapture(taken = true) })

            val nextUri = onMain { viewModel.startCapture(borrowerA1, targetContext) }
            assertNotNull(nextUri)
            assertNull(onMain { viewModel.finishCapture(taken = false) })
        } finally {
            onMain { store.clear() }
        }
    }

    private fun createViewModel(
        store: ViewModelStore,
        sessions: StateFlow<SessionState>,
    ): PayslipCameraViewModel {
        val factory = object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                @Suppress("UNCHECKED_CAST")
                return PayslipCameraViewModel(sessions) as T
            }
        }
        return ViewModelProvider(store, factory)[PayslipCameraViewModel::class.java]
    }

    private fun authenticatedSession(
        key: SessionKey,
        role: BackendRole,
    ): SessionState.Authenticated = SessionState.Authenticated(
        key = key,
        uid = key.uid,
        email = "${key.uid}@example.test",
        role = role,
    )

    private fun snapshotCaptureFiles(): Set<File> =
        captureDir.listFiles()?.toSet().orEmpty()

    private fun newlyCreatedFile(before: Set<File>): File {
        val added = snapshotCaptureFiles() - before
        assertEquals(1, added.size)
        return added.single()
    }

    private fun <T> onMain(block: () -> T): T {
        var result: T? = null
        var failure: Throwable? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            try {
                result = block()
            } catch (t: Throwable) {
                failure = t
            }
        }
        failure?.let { throw it }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }
}
