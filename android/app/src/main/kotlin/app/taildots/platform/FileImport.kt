package app.taildots.platform

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import app.taildots.core.Attachment
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

interface FileImporter {
    suspend fun import(uri: Uri): Result<Attachment>
}

class AndroidFileImporter(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher,
) : FileImporter {
    private val appContext = context.applicationContext

    override suspend fun import(uri: Uri): Result<Attachment> = withContext(ioDispatcher) {
        val resolver = appContext.contentResolver
        var destination: File? = null
        try {
            val displayName = queryDisplayName(uri) ?: uri.lastPathSegment?.substringAfterLast('/') ?: "file"
            val safeName = FileSinkNames.sanitize(displayName)
            val mime = resolver.getType(uri)?.takeIf { it.isNotBlank() } ?: guessMime(safeName)
            val kind = if (mime.startsWith("image/")) "image" else "file"
            val directory = File(appContext.cacheDir, "outgoing").apply { mkdirs() }
            val target = File(directory, "${UUID.randomUUID()}-$safeName")
            destination = target
            val input = resolver.openInputStream(uri)
                ?: return@withContext Result.failure(IOException("File access was denied. Choose the file again."))
            input.use { source ->
                FileOutputStream(target).use { sink -> source.copyTo(sink) }
            }
            val size = target.length()
            Result.success(Attachment(path = target.absolutePath, name = safeName, mime = mime, size = size, kind = kind))
        } catch (security: SecurityException) {
            destination?.delete()
            Result.failure(IOException("File access was denied. Choose the file again.", security))
        } catch (error: Throwable) {
            destination?.delete()
            val message = if (error is java.io.FileNotFoundException) {
                "File access was denied. Choose the file again."
            } else {
                "Could not read the selected file."
            }
            Result.failure(IOException(message, error))
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        val projection = arrayOf(OpenableColumns.DISPLAY_NAME)
        appContext.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) {
                    val value = cursor.getString(index)
                    if (!value.isNullOrBlank()) return value
                }
            }
        }
        return null
    }

    private fun guessMime(name: String): String {
        val extension = name.substringAfterLast('.', "").lowercase()
        return when (extension) {
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "txt" -> "text/plain"
            "pdf" -> "application/pdf"
            else -> "application/octet-stream"
        }
    }
}
