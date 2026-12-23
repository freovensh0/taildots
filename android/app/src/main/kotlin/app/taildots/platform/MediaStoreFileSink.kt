package app.taildots.platform

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.system.ErrnoException
import app.taildots.core.CoreFileSink
import java.io.File
import java.io.FileInputStream
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class FileSinkResponse(
    val path: String,
    val name: String,
    val error: String,
)

object FileSinkNames {
    private val json = Json { encodeDefaults = true }

    fun response(path: String, name: String, error: String = ""): String =
        json.encodeToString(FileSinkResponse(path = path, name = name, error = error))

    fun diskFull(): String = response(path = "", name = "", error = "disk_full")

    fun failure(message: String): String = response(path = "", name = "", error = message)

    fun sanitize(displayName: String): String {
        val base = displayName.substringAfterLast('/').substringAfterLast('\\').trim()
        val cleaned = base.replace(Regex("[\\u0000-\\u001F]"), "").trim('.', ' ')
        return cleaned.ifEmpty { "file" }
    }

    fun uniqueName(desired: String, existing: Set<String>): String {
        val safe = sanitize(desired)
        if (safe !in existing) return safe
        val dot = safe.lastIndexOf('.')
        val stem = if (dot > 0) safe.substring(0, dot) else safe
        val extension = if (dot > 0) safe.substring(dot) else ""
        var index = 1
        while (true) {
            val candidate = "$stem ($index)$extension"
            if (candidate !in existing) return candidate
            index += 1
        }
    }
}

class MediaStoreFileSink(
    context: Context,
    private val onError: (String) -> Unit = {},
) : CoreFileSink {
    private val appContext = context.applicationContext

    override fun publishFile(name: String, srcPath: String): String {
        val source = File(srcPath)
        if (!source.isFile) return FileSinkNames.failure("source_missing")
        val resolver = appContext.contentResolver
        val relativePath = "${Environment.DIRECTORY_DOWNLOADS}/taildots/"
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        var uri: Uri? = null
        try {
            val existing = queryExistingNames(collection, relativePath)
            val finalName = FileSinkNames.uniqueName(name, existing)
            val mime = appContext.contentResolver.getType(Uri.fromFile(source))
                ?: guessMime(finalName)
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, finalName)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            uri = resolver.insert(collection, values)
                ?: return FileSinkNames.failure("could not create download entry")
            FileInputStream(source).use { input ->
                val output = resolver.openOutputStream(uri)
                    ?: return finalizeFailure(uri, "could not open download stream")
                output.use { stream -> input.copyTo(stream, DEFAULT_BUFFER_SIZE) }
            }
            val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
            return FileSinkNames.response(path = uri.toString(), name = finalName)
        } catch (error: Throwable) {
            deleteQuietly(resolver, uri)
            if (isDiskFull(error)) {
                return FileSinkNames.diskFull()
            }
            val message = error.message?.takeIf { it.isNotBlank() } ?: "publish_failed"
            onError(message)
            return FileSinkNames.failure(message)
        }
    }

    private fun finalizeFailure(uri: Uri, message: String): String {
        deleteQuietly(appContext.contentResolver, uri)
        return FileSinkNames.failure(message)
    }

    private fun queryExistingNames(collection: Uri, relativePath: String): Set<String> {
        val names = mutableSetOf<String>()
        val projection = arrayOf(MediaStore.Downloads.DISPLAY_NAME)
        val selection = "${MediaStore.Downloads.RELATIVE_PATH} = ?"
        appContext.contentResolver.query(
            collection,
            projection,
            selection,
            arrayOf(relativePath),
            null,
        )?.use { cursor ->
            val column = cursor.getColumnIndexOrThrow(MediaStore.Downloads.DISPLAY_NAME)
            while (cursor.moveToNext()) {
                cursor.getString(column)?.let { names += it }
            }
        }
        return names
    }

    private fun deleteQuietly(resolver: android.content.ContentResolver, uri: Uri?) {
        if (uri != null) {
            runCatching { resolver.delete(uri, null, null) }
        }
    }

    private fun isDiskFull(error: Throwable): Boolean {
        var current: Throwable? = error
        while (current != null) {
            if (current is ErrnoException && current.errno == 28) return true
            val message = current.message?.lowercase().orEmpty()
            if (message.contains("enospc") || message.contains("no space left") || message.contains("disk full")) {
                return true
            }
            current = current.cause
        }
        return false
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
            "json" -> "application/json"
            "zip" -> "application/zip"
            else -> "application/octet-stream"
        }
    }
}
