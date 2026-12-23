package app.taildots.platform

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import app.taildots.core.InboxItem
import java.io.File

interface ItemLauncher {
    fun open(item: InboxItem): Result<Unit>
    fun share(item: InboxItem): Result<Unit>
}

class AndroidItemLauncher(context: Context) : ItemLauncher {
    private val appContext = context.applicationContext

    override fun open(item: InboxItem): Result<Unit> = launch(item, Intent.ACTION_VIEW)

    override fun share(item: InboxItem): Result<Unit> = launch(item, Intent.ACTION_SEND)

    private fun launch(item: InboxItem, action: String): Result<Unit> {
        val uri = resolveUri(item) ?: return Result.failure(IllegalStateException("File is no longer available."))
        val mime = mimeFor(item)
        val intent = Intent(action).apply {
            if (action == Intent.ACTION_SEND) {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
            } else {
                setDataAndType(uri, mime)
            }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            if (action == Intent.ACTION_SEND) {
                val chooser = Intent.createChooser(intent, "Share file").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                appContext.startActivity(chooser)
            } else {
                appContext.startActivity(intent)
            }
            Result.success(Unit)
        } catch (missing: ActivityNotFoundException) {
            Result.failure(IllegalStateException("No app can handle this file.", missing))
        } catch (error: Throwable) {
            Result.failure(IllegalStateException("File could not be opened.", error))
        }
    }

    private fun resolveUri(item: InboxItem): Uri? {
        val raw = item.path?.takeIf { it.isNotBlank() } ?: return null
        if (raw.startsWith("content://")) return Uri.parse(raw)
        val file = when {
            raw.startsWith("file://") -> Uri.parse(raw).path?.let(::File)
            else -> File(raw)
        } ?: return null
        if (!file.exists()) return null
        return runCatching {
            FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", file)
        }.getOrNull()
    }

    private fun mimeFor(item: InboxItem): String {
        val extension = item.name?.substringAfterLast('.', "")?.lowercase().orEmpty()
        val fromName = if (extension.isNotEmpty()) {
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
        } else {
            null
        }
        return fromName ?: when (item.kind) {
            "image" -> "image/*"
            else -> "application/octet-stream"
        }
    }
}
