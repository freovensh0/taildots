package app.taildots.ui

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Formatting {
    fun bytes(size: Long): String {
        if (size < 0) return "0 B"
        if (size < 1024) return "$size B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var value = size.toDouble() / 1024.0
        var index = 0
        while (value >= 1024.0 && index < units.lastIndex) {
            value /= 1024.0
            index += 1
        }
        return if (value >= 10.0) {
            String.format(Locale.US, "%.0f %s", value, units[index])
        } else {
            String.format(Locale.US, "%.1f %s", value, units[index])
        }
    }

    fun timestamp(epochMs: Long): String {
        if (epochMs <= 0L) return "—"
        val formatter = SimpleDateFormat("MMM d, HH:mm", Locale.getDefault())
        return formatter.format(Date(epochMs))
    }

    fun unixTimestamp(seconds: Long): String {
        if (seconds <= 0L) return "—"
        return timestamp(seconds * 1000L)
    }

    fun outboxStatus(status: String): String = when (status) {
        "pending" -> "PENDING"
        "sending" -> "SENDING"
        "done" -> "DELIVERED"
        "failed" -> "FAILED"
        "denied" -> "DENIED"
        "cancelled" -> "CANCELLED"
        "expired" -> "EXPIRED"
        else -> status.uppercase()
    }

    fun outboxProgress(item: app.taildots.core.OutboxItem): Float {
        if (item.status == "done") return 1f
        if (item.kind == "text") {
            return if (item.status == "sending") 0.5f else 0.1f
        }
        if (item.size <= 0L) return 0f
        return (item.progress.toDouble() / item.size.toDouble()).toFloat().coerceIn(0f, 1f)
    }

    fun kindLabel(kind: String): String = when (kind) {
        "text" -> "TEXT"
        "image" -> "IMAGE"
        else -> "FILE"
    }

    fun peerDisplay(name: String): String = name.ifBlank { "Unknown device" }

    fun canCancelOutbox(status: String): Boolean = status == "pending" || status == "sending"

    fun canRetryOutbox(status: String): Boolean = status == "failed" || status == "denied" || status == "cancelled"
}
