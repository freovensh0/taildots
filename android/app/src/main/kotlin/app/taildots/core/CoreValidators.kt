package app.taildots.core

object CoreLimits {
    const val MaxTextBytes: Long = 1L shl 20
    const val MaxFileBytes: Long = 10L * 1024L * 1024L * 1024L
    const val DeviceNameMaxLength: Int = 63
}

object Validators {
    private val deviceNamePattern = Regex("^[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?$")

    fun validateDeviceName(raw: String): String? {
        if (raw.isEmpty()) return "Enter a device name."
        if (raw.length > CoreLimits.DeviceNameMaxLength) return "Use 63 characters or fewer."
        if (!raw.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '-' }) {
            return "Use letters, digits and hyphens only."
        }
        if (raw.startsWith("-") || raw.endsWith("-")) return "Do not start or end with a hyphen."
        return if (deviceNamePattern.matches(raw)) null else "Use letters, digits and hyphens only."
    }

    fun validateAuthKey(raw: String): String? =
        if (raw.trim().isEmpty()) "Enter an auth key." else null

    fun validateText(text: String): String? {
        if (text.isBlank()) return "Enter a message."
        if (text.toByteArray(Charsets.UTF_8).size > CoreLimits.MaxTextBytes) {
            return "Text is too large. Maximum is 1 MB."
        }
        return null
    }

    fun validateFileSize(size: Long): String? =
        if (size > CoreLimits.MaxFileBytes) "File is too large. Maximum is 10 GB." else null

    fun validateTargets(selectedIds: Set<String>, validIds: Set<String>): String? {
        val active = selectedIds.intersect(validIds)
        return if (active.isEmpty()) "Select at least one device." else null
    }

    fun defaultDeviceName(model: String): String {
        val cleaned = buildString {
            model.forEach { ch ->
                when {
                    ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' -> append(ch)
                    ch == '-' || ch == ' ' || ch == '_' || ch == '.' -> append('-')
                }
            }
        }.trim('-').take(CoreLimits.DeviceNameMaxLength).trim('-')
        return cleaned.ifEmpty { "android" }
    }
}

data class Attachment(
    val path: String,
    val name: String,
    val mime: String,
    val size: Long,
    val kind: String,
) {
    val isImage: Boolean get() = kind == "image"
}

data class SendPayloadCheck(
    val error: String? = null,
)

object SendValidation {
    fun check(text: String, attachment: Attachment?, selectedIds: Set<String>, validIds: Set<String>): SendPayloadCheck {
        Validators.validateTargets(selectedIds, validIds)?.let { return SendPayloadCheck(it) }
        if (attachment != null) {
            Validators.validateFileSize(attachment.size)?.let { return SendPayloadCheck(it) }
            if (attachment.path.isBlank() || attachment.name.isBlank()) {
                return SendPayloadCheck("Choose a file first.")
            }
            return SendPayloadCheck()
        }
        Validators.validateText(text)?.let { return SendPayloadCheck(it) }
        return SendPayloadCheck()
    }
}
