package com.mortgee.al_mobile.data.ocr

import android.graphics.Bitmap
import android.graphics.Color
import android.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.math.BigDecimal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PayslipPhotoAnalyzerTest {

    @Test
    fun analyze_generatedJpeg_returnsParsedData_andDiscardsCaptureBeforeRecognition() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val capture = PayslipCapture.create(context)

        try {
            writeSyntheticJpeg(capture.file, width = 320, height = 180)
            var capturedRotation: Int? = null
            var fileExistedDuringRecognition: Boolean? = null

            val analyzer = PayslipPhotoAnalyzer { _, rotationDegrees ->
                capturedRotation = rotationDegrees
                fileExistedDuringRecognition = capture.file.exists()
                """
                Gross Pay: €4,250.50
                Total Deductions: €850.25
                Pay Frequency: Monthly
                """.trimIndent()
            }

            val result = runBlocking { analyzer.analyze(capture) }

            assertEquals(0, capturedRotation)
            assertEquals(false, fileExistedDuringRecognition)
            assertEquals(BigDecimal("4250.50"), result.grossPay)
            assertEquals(BigDecimal("850.25"), result.totalDeductions)
            assertEquals(PayslipPayFrequency.MONTHLY, result.payFrequency)
            assertEquals(BigDecimal("51006.00"), result.annualGrossEstimate)
            assertFalse(capture.file.exists())
        } finally {
            capture.discard()
        }
    }

    @Test
    fun analyze_withoutFrequency_doesNotComputeAnnualGrossEstimate() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val capture = PayslipCapture.create(context)

        try {
            writeSyntheticJpeg(capture.file, width = 200, height = 100)
            val analyzer = PayslipPhotoAnalyzer { _, _ ->
                """
                Gross Pay: 3000.00
                Total Deductions: 600.00
                """.trimIndent()
            }

            val result = runBlocking { analyzer.analyze(capture) }

            assertEquals(BigDecimal("3000.00"), result.grossPay)
            assertEquals(BigDecimal("600.00"), result.totalDeductions)
            assertNull(result.payFrequency)
            assertNull(result.annualGrossEstimate)
            assertFalse(capture.file.exists())
        } finally {
            capture.discard()
        }
    }

    @Test
    fun analyze_oversizedJpeg_downsamplesWithin2400Pixels() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val capture = PayslipCapture.create(context)

        try {
            writeSyntheticJpeg(capture.file, width = 3000, height = 1200)
            var decodedWidth = 0
            var decodedHeight = 0

            val analyzer = PayslipPhotoAnalyzer { bitmap, _ ->
                decodedWidth = bitmap.width
                decodedHeight = bitmap.height
                "Gross Pay: 2500.00"
            }

            val result = runBlocking { analyzer.analyze(capture) }

            assertTrue("Expected width <= 2400, was $decodedWidth", decodedWidth in 1..2400)
            assertTrue("Expected height <= 2400, was $decodedHeight", decodedHeight in 1..2400)
            assertEquals(1500, decodedWidth)
            assertEquals(600, decodedHeight)
            assertEquals(BigDecimal("2500.00"), result.grossPay)
            assertFalse(capture.file.exists())
        } finally {
            capture.discard()
        }
    }

    @Test
    fun analyze_exifRotate90_passes90DegreesToRecognizer() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val capture = PayslipCapture.create(context)

        try {
            writeSyntheticJpeg(capture.file, width = 240, height = 160)
            ExifInterface(capture.file.absolutePath).apply {
                setAttribute(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_ROTATE_90.toString(),
                )
                saveAttributes()
            }

            var capturedRotation: Int? = null
            val analyzer = PayslipPhotoAnalyzer { _, rotationDegrees ->
                capturedRotation = rotationDegrees
                "Gross Pay: 1000.00"
            }

            runBlocking { analyzer.analyze(capture) }

            assertEquals(90, capturedRotation)
            assertFalse(capture.file.exists())
        } finally {
            capture.discard()
        }
    }

    @Test
    fun analyze_corruptInput_throwsIoException_discardsCapture_andSkipsRecognizer() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val capture = PayslipCapture.create(context)

        try {
            capture.file.writeText("not-a-valid-jpeg-image")
            var recognizerInvoked = false
            val analyzer = PayslipPhotoAnalyzer { _, _ ->
                recognizerInvoked = true
                "Gross Pay: 9999.99"
            }

            try {
                runBlocking { analyzer.analyze(capture) }
                fail("Expected IOException for corrupt image")
            } catch (_: IOException) {
                // Expected.
            }

            assertFalse(recognizerInvoked)
            assertFalse(capture.file.exists())
        } finally {
            capture.discard()
        }
    }

    @Test
    fun analyze_mirroredExifOrientation_throwsIoException_discardsCapture_andSkipsRecognizer() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val capture = PayslipCapture.create(context)

        try {
            writeSyntheticJpeg(capture.file, width = 200, height = 120)
            ExifInterface(capture.file.absolutePath).apply {
                setAttribute(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_FLIP_HORIZONTAL.toString(),
                )
                saveAttributes()
            }

            var recognizerInvoked = false
            val analyzer = PayslipPhotoAnalyzer { _, _ ->
                recognizerInvoked = true
                "Gross Pay: 9999.99"
            }

            try {
                runBlocking { analyzer.analyze(capture) }
                fail("Expected IOException for mirrored EXIF orientation")
            } catch (_: IOException) {
                // Expected.
            }

            assertFalse(recognizerInvoked)
            assertFalse(capture.file.exists())
        } finally {
            capture.discard()
        }
    }

    @Test
    fun analyze_recognizerFailure_andCancellation_discardCapture() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext

        val failureCapture = PayslipCapture.create(context)
        try {
            writeSyntheticJpeg(failureCapture.file, width = 160, height = 120)
            val failingAnalyzer = PayslipPhotoAnalyzer { _, _ ->
                throw IllegalStateException("OCR failure")
            }

            try {
                runBlocking { failingAnalyzer.analyze(failureCapture) }
                fail("Expected IllegalStateException")
            } catch (_: IllegalStateException) {
                // Expected.
            }

            assertFalse(failureCapture.file.exists())
        } finally {
            failureCapture.discard()
        }

        val cancelCapture = PayslipCapture.create(context)
        try {
            writeSyntheticJpeg(cancelCapture.file, width = 160, height = 120)
            val cancellingAnalyzer = PayslipPhotoAnalyzer { _, _ ->
                throw CancellationException("Cancelled")
            }

            try {
                runBlocking { cancellingAnalyzer.analyze(cancelCapture) }
                fail("Expected CancellationException")
            } catch (_: CancellationException) {
                // Expected.
            }

            assertFalse(cancelCapture.file.exists())
        } finally {
            cancelCapture.discard()
        }
    }

    private fun writeSyntheticJpeg(file: File, width: Int, height: Int) {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.WHITE)
            FileOutputStream(file).use { out ->
                assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out))
                out.flush()
            }
        } finally {
            bitmap.recycle()
        }
    }
}
