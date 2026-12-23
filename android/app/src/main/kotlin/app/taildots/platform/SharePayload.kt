package app.taildots.platform

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import app.taildots.core.Attachment
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

data class SharedPayload(
    val text: String? = null,
    val attachment: Attachment? = null,
    val error: String? = null,
) {
    val isEmpty: Boolean get() = text == null && attachment == null && error == null
}

class SharePayloadStore {
    private val _payload = MutableStateFlow<SharedPayload?>(null)
    val payload: StateFlow<SharedPayload?> = _payload.asStateFlow()

    fun offer(payload: SharedPayload) {
        _payload.value = payload
    }

    fun consume() {
        _payload.value = null
    }
}

object ShareMime {
    fun normalize(raw: String?): String {
        val value = raw?.trim()?.lowercase().orEmpty()
        return if (value.isEmpty()) "*/*" else value
    }

    fun kindFor(mime: String): String = if (normalize(mime).startsWith("image/")) "image" else "file"
}

class ShareIntentReader(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher,
) {
    private val appContext = context.applicationContext

    suspend fun read(intent: Intent?): SharedPayload? {
        if (intent == null || intent.action != Intent.ACTION_SEND) return null
        val mime = ShareMime.normalize(intent.type)
        val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.takeIf { it.isNotBlank() }
        val stream = extractStream(intent)
        if (mime == "text/plain" && stream == null) {
            return if (text == null) {
                SharedPayload(error = "Nothing was shared.")
            } else {
                SharedPayload(text = text)
            }
        }
        if (stream == null) {
            return if (text != null) SharedPayload(text = text) else SharedPayload(error = "Nothing was shared.")
        }
        return withContext(ioDispatcher) { readAttachment(stream, mime) }
    }

    @Suppress("DEPRECATION")
    private fun extractStream(intent: Intent): Uri? =
        intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri

    private fun readAttachment(uri: Uri, mime: String): SharedPayload {
        var target: File? = null
        try {
            val resolver = appContext.contentResolver
            val displayName = queryDisplayName(uri) ?: uri.lastPathSegment?.substringAfterLast('/') ?: "shared-file"
            val safeName = FileSinkNames.sanitize(displayName)
            val resolvedMime = if (mime == "*/*") {
                resolver.getType(uri) ?: "application/octet-stream"
            } else {
                mime
            }
            val directory = File(appContext.cacheDir, "share").apply { mkdirs() }
            val destination = File(directory, "${UUID.randomUUID()}-$safeName")
            target = destination
            val input = resolver.openInputStream(uri)
                ?: return SharedPayload(error = "File access was denied. Choose the file again.")
            input.use { source ->
                FileOutputStream(destination).use { sink -> source.copyTo(sink) }
            }
            val attachment = Attachment(
                path = destination.absolutePath,
                name = safeName,
                mime = resolvedMime,
                size = destination.length(),
                kind = ShareMime.kindFor(resolvedMime),
            )
            return SharedPayload(attachment = attachment)
        } catch (security: SecurityException) {
            target?.delete()
            return SharedPayload(error = "File access was denied. Choose the file again.")
        } catch (error: Throwable) {
            target?.delete()
            return SharedPayload(error = "The shared file could not be read.")
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        return runCatching {
            appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (index >= 0) cursor.getString(index) else null
                    } else {
                        null
                    }
                }
        }.getOrNull()
    }
}
