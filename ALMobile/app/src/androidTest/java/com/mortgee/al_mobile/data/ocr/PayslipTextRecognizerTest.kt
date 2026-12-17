package com.mortgee.al_mobile.data.ocr

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.math.BigDecimal
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PayslipTextRecognizerTest {

    @Test
    fun recognize_syntheticGrossPayBitmap_parsesExactAmount() {
        val bitmap = createSyntheticPayslipBitmap(
            lines = listOf(
                "Gross Pay: 4250.50",
                "Total Deductions: 850.25",
            ),
        )
        val recognizedText = runBlocking {
            withTimeout(RECOGNITION_TIMEOUT_MS) {
                PayslipTextRecognizer.recognize(bitmap)
            }
        }
        val parsedGrossPay = PayslipGrossPayParser.parse(recognizedText)
        assertEquals(BigDecimal("4250.50"), parsedGrossPay)
    }

    @Test(expected = IllegalArgumentException::class)
    fun recognize_rejectsInvalidRotation() {
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        try {
            runBlocking {
                withTimeout(VALIDATION_TIMEOUT_MS) {
                    PayslipTextRecognizer.recognize(bitmap, rotationDegrees = 45)
                }
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun createSyntheticPayslipBitmap(lines: List<String>): Bitmap {
        val bitmap = Bitmap.createBitmap(1000, 360, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 56f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }

        var baselineY = 120f
        for (line in lines) {
            canvas.drawText(line, 60f, baselineY, paint)
            baselineY += 120f
        }
        return bitmap
    }

    private companion object {
        const val RECOGNITION_TIMEOUT_MS = 45_000L
        const val VALIDATION_TIMEOUT_MS = 15_000L
    }
}
