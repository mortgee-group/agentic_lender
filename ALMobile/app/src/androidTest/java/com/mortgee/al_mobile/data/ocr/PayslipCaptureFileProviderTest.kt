package com.mortgee.al_mobile.data.ocr

import android.content.ContentResolver
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PayslipCaptureFileProviderTest {

    @Test
    fun create_providesScopedCacheContentUri_allowsUriRoundTrip_andDiscardsFile() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val capture = PayslipCapture.create(context)

        try {
            assertEquals(ContentResolver.SCHEME_CONTENT, capture.uri.scheme)
            assertEquals("${context.packageName}.payslip_capture", capture.uri.authority)

            val expectedDir = File(context.cacheDir, "payslip_capture").canonicalFile
            assertTrue(capture.file.exists())
            assertTrue(capture.file.name.startsWith("payslip-"))
            assertEquals(expectedDir, capture.file.canonicalFile.parentFile)

            val payload = byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05)
            context.contentResolver.openOutputStream(capture.uri).use { out ->
                assertNotNull(out)
                out!!.write(payload)
                out.flush()
            }

            val readBack = context.contentResolver.openInputStream(capture.uri).use { input ->
                assertNotNull(input)
                input!!.readBytes()
            }
            assertArrayEquals(payload, readBack)

            assertTrue(capture.discard())
            assertFalse(capture.file.exists())
        } finally {
            capture.discard()
        }
    }

    @Test
    fun create_generatesUniqueFiles_andDiscardRemovesOnlyOwnFile() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val first = PayslipCapture.create(context)
        val second = PayslipCapture.create(context)

        try {
            assertNotEquals(first.file.canonicalPath, second.file.canonicalPath)
            assertNotEquals(first.uri, second.uri)

            assertTrue(first.discard())
            assertFalse(first.file.exists())
            assertTrue(second.file.exists())

            assertTrue(second.discard())
            assertFalse(second.file.exists())
        } finally {
            first.discard()
            second.discard()
        }
    }
}
