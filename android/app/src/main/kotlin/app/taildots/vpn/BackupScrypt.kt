package app.taildots.vpn

// Derived from Unbraid Backup scrypt wrapper, GPL-3.0-or-later.

/** Backup KDF helpers isolated for envelope tests. */
object BackupScrypt {
    const val MIN_LOG_N = 10
    const val MAX_LOG_N = 20
    const val MIN_R = 1
    const val MAX_R = 16
    const val MIN_P = 1
    const val MAX_P = 4
    const val MAX_MEMORY = 128L shl 20
    const val MAX_WORK = 1L shl 21

    fun allowed(logN: Int, r: Int, p: Int): Boolean =
        logN in MIN_LOG_N..MAX_LOG_N && r in MIN_R..MAX_R && p in MIN_P..MAX_P &&
            (r.toLong() shl logN) * 128 <= MAX_MEMORY &&
            p.toLong() * (r.toLong() shl logN) <= MAX_WORK

    fun derive(pass: String, salt: ByteArray, logN: Int, r: Int, p: Int, length: Int = 64): ByteArray {
        require(allowed(logN, r, p))
        return Scrypt.derive(pass.toByteArray(Charsets.UTF_8), salt, 1 shl logN, r, p, length)
    }
}
