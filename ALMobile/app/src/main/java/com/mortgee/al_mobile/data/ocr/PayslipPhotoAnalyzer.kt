package com.mortgee.al_mobile.data.ocr

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ExifInterface
import java.io.File
import java.io.IOException
import java.math.BigDecimal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class PayslipPhotoAnalysisResult(
    val grossPay: BigDecimal? = null,
    val totalDeductions: BigDecimal? = null,
    val payFrequency: PayslipPayFrequency? = null,
) {
    val annualGrossEstimate: BigDecimal?
        get() = if (grossPay != null && payFrequency != null) {
            com.mortgee.al_mobile.data.ocr.annualGrossEstimate(grossPay, payFrequency)
        } else {
            null
        }
}

internal class PayslipPhotoAnalyzer internal constructor(
    private val recognizeText: suspend (Bitmap, Int) -> String = PayslipTextRecognizer::recognize,
) {
    suspend fun analyze(capture: PayslipCapture): PayslipPhotoAnalysisResult {
        return try {
            val decoded = decodeAndDiscardCapture(capture)
            val recognizedText = recognizeText(decoded.bitmap, decoded.rotationDegrees)
            PayslipPhotoAnalysisResult(
                grossPay = PayslipGrossPayParser.parse(recognizedText),
                totalDeductions = PayslipGrossPayParser.parseTotalDeductions(recognizedText),
                payFrequency = PayslipPayFrequency.parse(recognizedText),
            )
        } finally {
            capture.discard()
        }
    }

    private suspend fun decodeAndDiscardCapture(capture: PayslipCapture): DecodedCapture =
        withContext(Dispatchers.IO) {
            val file = capture.file
            if (!file.isFile || !file.canRead()) {
                throw IOException("Payslip capture file is missing or unreadable")
            }

            val boundsOptions = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            BitmapFactory.decodeFile(file.absolutePath, boundsOptions)
            val rawWidth = boundsOptions.outWidth
            val rawHeight = boundsOptions.outHeight
            if (rawWidth <= 0 || rawHeight <= 0) {
                throw IOException("Unsupported or corrupt payslip image")
            }

            val rotationDegrees = readRotationDegrees(file)
            val decodeOptions = BitmapFactory.Options().apply {
                inSampleSize = calculateInSampleSize(rawWidth, rawHeight)
            }
            val bitmap = BitmapFactory.decodeFile(file.absolutePath, decodeOptions)
                ?: throw IOException("Unable to decode payslip image")
            if (bitmap.width <= 0 || bitmap.height <= 0) {
                throw IOException("Decoded payslip image has invalid dimensions")
            }

            capture.discard()
            DecodedCapture(bitmap = bitmap, rotationDegrees = rotationDegrees)
        }

    private fun readRotationDegrees(file: File): Int {
        val exif = ExifInterface(file.absolutePath)
        return when (
            exif.getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        ) {
            ExifInterface.ORIENTATION_UNDEFINED,
            ExifInterface.ORIENTATION_NORMAL,
            -> 0
            ExifInterface.ORIENTATION_ROTATE_90 -> 90
            ExifInterface.ORIENTATION_ROTATE_180 -> 180
            ExifInterface.ORIENTATION_ROTATE_270 -> 270
            else -> throw IOException("Unsupported payslip image EXIF orientation")
        }
    }

    private data class DecodedCapture(
        val bitmap: Bitmap,
        val rotationDegrees: Int,
    )

    internal companion object {
        const val MAX_BITMAP_DIMENSION_PX = 2400

        internal fun calculateInSampleSize(
            width: Int,
            height: Int,
            maxDimensionPx: Int = MAX_BITMAP_DIMENSION_PX,
        ): Int {
            require(width > 0 && height > 0) { "Bitmap dimensions must be positive" }
            require(maxDimensionPx > 0) { "maxDimensionPx must be positive" }
            var sampleSize = 1
            while (
                width.toLong() > maxDimensionPx.toLong() * sampleSize ||
                height.toLong() > maxDimensionPx.toLong() * sampleSize
            ) {
                sampleSize *= 2
            }
            return sampleSize
        }
    }
}
