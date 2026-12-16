package com.mortgee.al_mobile.data.ocr

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException

class PayslipCaptureFileProvider : FileProvider()

class PayslipCapture private constructor(
    val file: File,
    val uri: Uri,
) {
    fun discard(): Boolean = file.delete()

    companion object {
        private const val CACHE_SUBDIR = "payslip_capture"
        private const val AUTHORITY_SUFFIX = ".payslip_capture"
        private const val FILE_PREFIX = "payslip-"
        private const val FILE_SUFFIX = ".jpg"

        fun create(context: Context): PayslipCapture {
            val captureDir = File(context.cacheDir, CACHE_SUBDIR)
            if (!captureDir.isDirectory && !captureDir.mkdirs() && !captureDir.isDirectory) {
                throw IOException("Unable to create payslip capture cache directory")
            }
            val file = File.createTempFile(FILE_PREFIX, FILE_SUFFIX, captureDir)
            val authority = "${context.packageName}$AUTHORITY_SUFFIX"
            val uri = try {
                FileProvider.getUriForFile(context, authority, file)
            } catch (t: Throwable) {
                file.delete()
                throw t
            }
            return PayslipCapture(file = file, uri = uri)
        }
    }
}
