package app.taildots.core

enum class CoreErrorKind {
    DeviceOffline,
    Denied,
    Expired,
    AlreadyPaired,
    NotFound,
    Conflict,
    Forbidden,
    Unauthorized,
    TooLarge,
    DiskFull,
    SourceMissing,
    SourceChanged,
    Busy,
    Unavailable,
    Timeout,
    Unknown,
}

data class CoreFailure(
    val kind: CoreErrorKind,
    val detail: String,
) : Exception(detail)

object CoreErrors {
    fun classify(error: Throwable): CoreErrorKind {
        val message = (error.message ?: error.toString()).lowercase()
        return when {
            message.contains("device_offline") || message.contains("device offline") ||
                message.contains("device is offline") -> CoreErrorKind.DeviceOffline
            message.contains("denied") -> CoreErrorKind.Denied
            message.contains("expired") -> CoreErrorKind.Expired
            message.contains("already paired") || message.contains("already_paired") -> CoreErrorKind.AlreadyPaired
            message.contains("source_missing") || message.contains("source file not accessible") ||
                message.contains("source path is a directory") -> CoreErrorKind.SourceMissing
            message.contains("source_changed") || message.contains("could not read source file") ->
                CoreErrorKind.SourceChanged
            message.contains("disk_full") || message.contains("disk full") || message.contains("no space") ->
                CoreErrorKind.DiskFull
            message.contains("too_large") || message.contains("too large") || message.contains("exceeds") ->
                CoreErrorKind.TooLarge
            message.contains("timeout") || message.contains("timed out") || message.contains("deadline") ->
                CoreErrorKind.Timeout
            message.contains("forbidden") || message.contains("403") || message.contains("not paired") ||
                message.contains("permission is not granted") -> CoreErrorKind.Forbidden
            message.contains("unauthorized") || message.contains("401") -> CoreErrorKind.Unauthorized
            message.contains("not_found") || message.contains("not found") -> CoreErrorKind.NotFound
            message.contains("busy") || message.contains("too many") -> CoreErrorKind.Busy
            message.contains("conflict") || message.contains("409") || message.contains("already ") ->
                CoreErrorKind.Conflict
            message.contains("not running") || message.contains("not available") ||
                message.contains("core") && message.contains("stopped") -> CoreErrorKind.Unavailable
            else -> CoreErrorKind.Unknown
        }
    }

    fun pairingMessage(error: Throwable): String = when (classify(error)) {
        CoreErrorKind.DeviceOffline -> "Device is offline. Pairing needs the peer online."
        CoreErrorKind.Denied -> "Pairing request was denied."
        CoreErrorKind.Expired -> "Pairing request expired. Try again."
        CoreErrorKind.AlreadyPaired -> "Device is already paired."
        CoreErrorKind.NotFound -> "Device was not found on the tailnet."
        CoreErrorKind.Timeout -> "Pairing request timed out. Try again."
        CoreErrorKind.Unavailable -> "Tailnet core is not running."
        else -> detailOrFallback(error, "Pairing failed.")
    }

    fun loginMessage(error: Throwable): String {
        val raw = (error.message ?: "").lowercase()
        return when {
            raw.contains("expired") -> "Auth key has expired. Create a new key and try again."
            raw.contains("invalid") || raw.contains("unauthorized") || raw.contains("auth") ||
                raw.contains("401") -> "Auth key was rejected. Check the key and try again."
            raw.contains("timeout") || raw.contains("timed out") || raw.contains("deadline") ->
                "Sign-in timed out. Check the connection and try again."
            else -> detailOrFallback(error, "Sign-in failed. Check the connection and try again.")
        }
    }

    fun userMessage(error: Throwable, fallback: String = "Something went wrong."): String = when (classify(error)) {
        CoreErrorKind.DeviceOffline -> "Device is offline."
        CoreErrorKind.Denied -> "Permission was denied."
        CoreErrorKind.Expired -> "Request expired."
        CoreErrorKind.AlreadyPaired -> "Device is already paired."
        CoreErrorKind.NotFound -> "Item was not found."
        CoreErrorKind.DiskFull -> "Device storage is full."
        CoreErrorKind.TooLarge -> "Payload is too large."
        CoreErrorKind.SourceMissing -> "Source file is missing."
        CoreErrorKind.SourceChanged -> "Source file changed during send."
        CoreErrorKind.Busy -> "Too many transfers in progress. Try again shortly."
        CoreErrorKind.Unauthorized, CoreErrorKind.Forbidden -> "Permission is no longer granted."
        CoreErrorKind.Conflict -> "The item changed. Refresh and try again."
        CoreErrorKind.Unavailable -> "Tailnet core is not running."
        CoreErrorKind.Timeout -> "The operation timed out."
        CoreErrorKind.Unknown -> detailOrFallback(error, fallback)
    }

    fun loginUserMessage(error: Throwable): String = loginMessage(error)

    fun inboxActionMessage(error: Throwable): String = when (classify(error)) {
        CoreErrorKind.Conflict -> "Cancel the pending item before deleting."
        CoreErrorKind.NotFound -> "Item is no longer in the inbox."
        else -> userMessage(error, "Inbox action failed.")
    }

    fun renameMessage(error: Throwable): String = detailOrFallback(error, "Device name could not be updated.")

    fun clipboardMessage(error: Throwable): String = when (classify(error)) {
        CoreErrorKind.Forbidden -> "Clipboard grant is off or sync is disabled for this device."
        CoreErrorKind.Unauthorized -> "Device is no longer paired."
        CoreErrorKind.Unavailable -> "Tailnet core is not running."
        else -> detailOrFallback(error, "Clipboard update failed.")
    }

    private fun detailOrFallback(error: Throwable, fallback: String): String {
        val detail = error.message?.trim().orEmpty()
        return if (detail.isEmpty()) fallback else detail
    }
}
