package com.headphonealarm.keepalive

import com.headphonealarm.keepalive.RecoveryPolicy.ProcessExit.OTHER
import com.headphonealarm.keepalive.RecoveryPolicy.ProcessExit.UNCONFIRMED
import com.headphonealarm.keepalive.RecoveryPolicy.ProcessExit.USER_STOP
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecoveryPolicyTest {
    @Test
    fun onlyRestartsAnInstalledAndRunningPackageForTheObservedUser() {
        val dump = """
            Packages:
              Package [com.headphonealarm]:
                appId=10142
                User 0: installed=true hidden=false suspended=false stopped=true enabled=0
                User 10: installed=true hidden=false suspended=false stopped=false enabled=0
        """.trimIndent()

        assertFalse(RecoveryPolicy.packageCanRestart(dump, 10142))
        assertTrue(RecoveryPolicy.packageCanRestart(dump, 1010142))
        assertFalse(RecoveryPolicy.packageCanRestart(dump, 1010143))
        assertFalse(RecoveryPolicy.packageCanRestart(dump.replace("suspended=false", "suspended=true"), 1010142))
        assertFalse(RecoveryPolicy.packageCanRestart(dump.replace("enabled=0", "enabled=3"), 1010142))
        assertFalse(RecoveryPolicy.packageCanRestart("", 10142))
    }

    @Test
    fun distinguishesManualStopFromMemoryReclaimAndRecentTaskRemoval() {
        val manualStop = """
              ApplicationExitInfo #0:
                timestamp=2026-11-22 12:00:00.000 pid=1234 realUid=10142 packageUid=10142 definingUid=10142 user=0
                process=com.headphonealarm reason=10 (USER REQUESTED) subreason=23 (STOP APP) status=0
        """.trimIndent()

        assertEquals(USER_STOP, RecoveryPolicy.processExit(manualStop, 10142, 1234))
        assertEquals(UNCONFIRMED, RecoveryPolicy.processExit(manualStop, 10142, 123))
        assertEquals(UNCONFIRMED, RecoveryPolicy.processExit(manualStop, 10143, 1234))
        assertEquals(OTHER, RecoveryPolicy.processExit(manualStop.replace("reason=10", "reason=3"), 10142, 1234))
        assertEquals(OTHER, RecoveryPolicy.processExit(manualStop.replace("subreason=23", "subreason=22"), 10142, 1234))
    }

    @Test
    fun readsSingleLineAndSpacedMultilineRecordsWithoutCrossingRecordBoundaries() {
        val identity = "pid=1234 packageUid=10142"
        assertEquals(USER_STOP, RecoveryPolicy.processExit("$identity reason=11", 10142, 1234))
        assertEquals(USER_STOP, RecoveryPolicy.processExit("$identity\n\nprocess=com.headphonealarm reason=10", 10142, 1234))
        val next = "ApplicationExitInfo #1:\n  pid=91 packageUid=10142\n  reason=3"
        assertEquals(UNCONFIRMED, RecoveryPolicy.processExit("$identity\n$next", 10142, 1234))
        assertEquals(OTHER, RecoveryPolicy.processExit("$next\nApplicationExitInfo #2:\n$identity\nreason=2", 10142, 1234))
        assertEquals(UNCONFIRMED, RecoveryPolicy.processExit("no exit records", 10142, 1234))
    }

    @Test
    fun acceptsPerFieldAndroid11And12ExitInfoAndUnknownReasonsStayUnconfirmed() {
        val identity = "ApplicationExitInfo #0:\n  pid=1234\n  realUid=10142\n  packageUid=10142"
        assertEquals(OTHER, RecoveryPolicy.processExit("$identity\n  reason=3 (LOW MEMORY)", 10142, 1234))
        assertEquals(USER_STOP, RecoveryPolicy.processExit("$identity\n  reason=10 (USER REQUESTED)", 10142, 1234))
        assertEquals(OTHER, RecoveryPolicy.processExit("$identity\n  reason=10\n  subreason=22", 10142, 1234))
        assertEquals(UNCONFIRMED, RecoveryPolicy.processExit("$identity\n  reason=0", 10142, 1234))
    }
}
