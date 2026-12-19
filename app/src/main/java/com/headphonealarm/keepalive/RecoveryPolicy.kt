package com.headphonealarm.keepalive

/** Android assigns one UID range to each user, with the same app ID in each range. */
internal const val UID_RANGE_PER_USER = 100_000

internal object RecoveryPolicy {
    enum class ProcessExit { UNCONFIRMED, USER_STOP, OTHER }

    fun packageCanRestart(dump: String, uid: Int): Boolean {
        val appId = uid % UID_RANGE_PER_USER
        val user = uid / UID_RANGE_PER_USER
        val lines = dump.lineSequence().map(String::trim)
        if (lines.none { it == "appId=$appId" || it == "userId=$appId" }) return false
        val flags = lines.firstOrNull { it.startsWith("User $user:") }
            ?.split(' ')?.toSet() ?: return false
        return "installed=true" in flags && "stopped=false" in flags &&
            "hidden=true" !in flags && "suspended=true" !in flags &&
            ("enabled=0" in flags || "enabled=1" in flags)
    }

    fun processExit(dump: String, uid: Int, pid: Int): ProcessExit {
        // Android 11/12 print one field per line; newer systems group fields on a few lines.
        // Read only fields from one record, regardless of wrapping.
        val record = recordHeader.splitToSequence(dump).firstOrNull {
            pidField.field(it) == pid && uidField.field(it) == uid
        } ?: return ProcessExit.UNCONFIRMED
        return when (reasonField.field(record)) {
            null, 0 -> ProcessExit.UNCONFIRMED
            11 -> ProcessExit.USER_STOP // Android user/profile stopped.
            10 -> if (subreasonField.field(record) == 22) ProcessExit.OTHER else ProcessExit.USER_STOP
            else -> ProcessExit.OTHER
        }
    }

    private fun Regex.field(record: String) = find(record)?.groupValues?.get(1)?.toIntOrNull()

    private val recordHeader = Regex("""(?m)^[ \t]*ApplicationExitInfo[ \t]+#?\d+:""")
    private val pidField = Regex("""(?:^|\s)pid=(\d+)\b""")
    private val uidField = Regex("""(?:^|\s)packageUid=(\d+)\b""")
    private val reasonField = Regex("""(?:^|\s)reason=(\d+)\b""")
    private val subreasonField = Regex("""(?:^|\s)subreason=(\d+)\b""")
}
