package com.torxone.app.media

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File

/** Camera grants cover only this private temporary directory, never the media store. */
class CameraCaptureProvider : FileProvider()

object CameraCaptureStorage {
    private const val DIRECTORY = "camera-captures"
    private const val URI_ROOT = "camera_capture"

    fun create(context: Context): Uri {
        val directory = File(context.cacheDir, DIRECTORY)
        check(directory.isDirectory || directory.mkdirs()) { "Cannot create camera capture directory" }
        val file = File.createTempFile("camera_", ".jpg", directory)
        return try {
            FileProvider.getUriForFile(context, "${context.packageName}.camera", file)
        } catch (error: Exception) {
            file.delete()
            throw error
        }
    }

    /** Delete only app-created capture files; picked/gallery photos are never deleted. */
    fun discard(context: Context, uri: Uri?) {
        if (uri == null || uri.scheme != "content" || uri.authority != "${context.packageName}.camera") return
        val segments = uri.pathSegments
        if (segments.size != 2 || segments[0] != URI_ROOT || !segments[1].matches(Regex("camera_[A-Za-z0-9_-]+\\.jpg"))) return
        runCatching {
            val directory = File(context.cacheDir, DIRECTORY).canonicalFile
            val file = File(directory, segments[1]).canonicalFile
            if (file.parentFile == directory) file.delete()
        }
    }
}
