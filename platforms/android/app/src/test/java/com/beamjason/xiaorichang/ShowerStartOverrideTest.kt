package com.beamjason.xiaorichang

import com.beamjason.xiaorichang.data.DebtShowerVisit
import com.beamjason.xiaorichang.data.ShowerOverrideStorage
import com.beamjason.xiaorichang.data.ShowerStartOverride
import com.beamjason.xiaorichang.data.ShowerStartOverrideController
import com.beamjason.xiaorichang.data.TapStreak
import java.security.MessageDigest
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShowerStartOverrideTest {
    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xff) }

    private class MemoryOverrideStorage(
        var stored: Boolean = false,
        var failLoad: Boolean = false,
        var failSave: Boolean = false
    ) : ShowerOverrideStorage {
        var saveCalls = 0
        override fun load(): Boolean {
            if (failLoad) error("unreadable store")
            return stored
        }

        override fun save(on: Boolean) {
            saveCalls++
            if (failSave) error("write failed")
            stored = on
        }
    }

    @Test fun normalizeStripsAllWhitespaceAndUppercases() {
        assertEquals("FIXTURECODE", ShowerStartOverride.normalize("  fixture\t code\n"))
        assertEquals("", ShowerStartOverride.normalize(" \t\n "))
    }

    @Test fun matchesChecksNormalizedDigestOnly() {
        val fixtureDigest = sha256("FIXTURECODE")
        assertTrue(ShowerStartOverride.matches("fixture code", fixtureDigest))
        assertTrue(ShowerStartOverride.matches("  Fixture\tCode ", fixtureDigest))
        assertTrue(ShowerStartOverride.matches("FIXTURECODE", fixtureDigest.uppercase(Locale.ROOT)))
        assertFalse(ShowerStartOverride.matches("", fixtureDigest))
        assertFalse(ShowerStartOverride.matches("   ", fixtureDigest))
        assertFalse(ShowerStartOverride.matches("wrong", fixtureDigest))
    }

    @Test fun defaultDigestMatchesIosLengthAndFormat() {
        assertTrue(ShowerStartOverride.DIGEST.matches(Regex("[0-9a-f]{64}")))
        assertEquals("06c4a8ccadd67692701e20e595ef93f0763d3431b8f743314cf151ca180a642a", ShowerStartOverride.DIGEST)
    }

    @Test fun tapStreakRequiresFiveTapsWithinOneSecondGap() {
        val streak = TapStreak(count = 5, gapMs = 1_000L)
        assertFalse(streak.register(0L))
        assertFalse(streak.register(400L))
        assertFalse(streak.register(800L))
        assertFalse(streak.register(1_800L))
        assertTrue(streak.register(2_800L))
        // Streak resets after triggering.
        assertFalse(streak.register(2_900L))
    }

    @Test fun tapStreakRestartsAfterGapOverOneSecondOrBackwardClock() {
        val streak = TapStreak(count = 5, gapMs = 1_000L)
        assertFalse(streak.register(0L))
        assertFalse(streak.register(500L))
        assertFalse(streak.register(1_000L))
        assertFalse(streak.register(1_500L))
        // 1_100ms gap restarts count at 1.
        assertFalse(streak.register(2_600L))
        assertFalse(streak.register(3_000L))
        assertFalse(streak.register(3_400L))
        assertFalse(streak.register(3_800L))
        assertTrue(streak.register(4_200L))

        assertFalse(streak.register(5_000L))
        assertFalse(streak.register(4_900L)) // backward clock restarts at 1
        assertFalse(streak.register(5_000L))
        assertFalse(streak.register(5_100L))
        assertFalse(streak.register(5_200L))
        assertTrue(streak.register(5_300L))
    }

    @Test fun debtVisitIgnoresTapsWhileAlreadyOn() {
        val visit = DebtShowerVisit()
        for (t in listOf(0L, 200L, 400L, 600L, 800L)) {
            assertFalse(visit.tapVersion(t, on = true))
        }
        assertFalse(visit.asking)
    }

    @Test fun debtVisitWrongPhraseStaysHiddenAndRightPhraseRevealsGroup() {
        val visit = DebtShowerVisit()
        visit.appeared(on = false, pendingUnstored = false)
        assertFalse(visit.rowShown)

        for (t in listOf(0L, 200L, 400L, 600L)) assertFalse(visit.tapVersion(t, on = false))
        assertTrue(visit.tapVersion(800L, on = false))
        assertTrue(visit.asking)

        visit.confirmed(on = false)
        assertFalse(visit.asking)
        assertFalse(visit.rowShown)
        assertEquals(0, visit.unlocked)

        visit.confirmed(on = true)
        assertFalse(visit.asking)
        assertTrue(visit.rowShown)
        assertEquals(1, visit.unlocked)
    }

    @Test fun debtVisitKeepsGroupUntilPageLeftAndAcrossUnstoredTurnOff() {
        val visit = DebtShowerVisit()
        visit.appeared(on = true, pendingUnstored = false)
        assertTrue(visit.shows(pendingUnstored = false))

        visit.changed(on = false)
        assertTrue(visit.shows(pendingUnstored = false))

        visit.appeared(on = false, pendingUnstored = false)
        assertFalse(visit.shows(pendingUnstored = false))

        visit.appeared(on = false, pendingUnstored = true)
        assertTrue(visit.shows(pendingUnstored = true))
    }

    @Test fun controllerFailsClosedOnReadAndWriteErrorsAndTracksUnstoredTurnOff() {
        val unreadable = MemoryOverrideStorage(stored = true, failLoad = true)
        val unreadableController = ShowerStartOverrideController(unreadable)
        assertFalse(unreadableController.isOn)

        val storage = MemoryOverrideStorage(failSave = true)
        val controller = ShowerStartOverrideController(storage)
        val fixtureDigest = sha256("FIXTURECODE")

        // Wrong phrase does not touch storage.
        assertFalse(controller.tryUnlock("wrong", fixtureDigest))
        assertEquals(0, storage.saveCalls)

        // Turning on fails closed when persistence fails.
        assertFalse(controller.tryUnlock("fixture code", fixtureDigest))
        assertFalse(controller.isOn)
        assertFalse(controller.turnOffUnstored)

        // Turning on succeeds when persistence works and survives restart.
        storage.failSave = false
        assertTrue(controller.tryUnlock("fixture code", fixtureDigest))
        assertTrue(controller.isOn)
        assertTrue(ShowerStartOverrideController(storage).isOn)

        // Turning off when persistence fails disables in memory immediately and flags retry.
        storage.failSave = true
        assertFalse(controller.set(false))
        assertFalse(controller.isOn)
        assertTrue(controller.turnOffUnstored)

        // Successful retry clears the unstored flag and removes stored override.
        storage.failSave = false
        assertTrue(controller.set(false))
        assertFalse(controller.isOn)
        assertFalse(controller.turnOffUnstored)
        assertFalse(ShowerStartOverrideController(storage).isOn)
    }
}
