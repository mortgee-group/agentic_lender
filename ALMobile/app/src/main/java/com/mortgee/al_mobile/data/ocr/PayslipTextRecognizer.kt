package com.mortgee.al_mobile.data.ocr

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.tasks.await

object PayslipTextRecognizer {
    private val VALID_ROTATION_DEGREES = setOf(0, 90, 180, 270)

    suspend fun recognize(bitmap: Bitmap, rotationDegrees: Int = 0): String {
        require(rotationDegrees in VALID_ROTATION_DEGREES) {
            "rotationDegrees must be one of 0, 90, 180, or 270"
        }
        val inputImage = InputImage.fromBitmap(bitmap, rotationDegrees)
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        return try {
            recognizer.process(inputImage).await().text
        } finally {
            recognizer.close()
        }
    }
}
