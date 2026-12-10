package com.beamjason.xiaorichang.data

import com.beamjason.xiaorichang.security.SecureStore
import java.security.MessageDigest
import java.util.Locale

/** Phrase check for allowing a shower start below zero, verified against its SHA-256 digest only. */
internal object ShowerStartOverride {
    const val DIGEST = "06c4a8ccadd67692701e20e595ef93f0763d3431b8f743314cf151ca180a642a"

    fun normalize(input: String): String =
        input.filter { !it.isWhitespace() }.uppercase(Locale.ROOT)

    fun matches(input: String, digest: String = DIGEST): Boolean {
        val normalized = normalize(input)
        if (normalized.isEmpty()) return false
        val hex = MessageDigest.getInstance("SHA-256")
            .digest(normalized.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xff) }
        return hex == digest.lowercase(Locale.ROOT)
    }
}

/** Counts consecutive taps where each adjacent gap is within [gapMs]. */
internal class TapStreak(private val count: Int = 5, private val gapMs: Long = 1_000L) {
    private var taps = 0
    private var lastAtMs: Long? = null

    fun register(atMs: Long): Boolean {
        val prev = lastAtMs
        taps = if (prev != null && atMs >= prev && atMs - prev <= gapMs) taps + 1 else 1
        lastAtMs = atMs
        if (taps >= count) {
            reset()
            return true
        }
        return false
    }

    fun reset() {
        taps = 0
        lastAtMs = null
    }
}

/** Page-visit state for the version tap trigger and debt-shower setting group. */
internal class DebtShowerVisit(count: Int = 5, gapMs: Long = 1_000L) {
    private val streak = TapStreak(count, gapMs)
    var rowShown: Boolean = false
        private set
    var asking: Boolean = false
        private set
    var unlocked: Int = 0
        private set

    fun appeared(on: Boolean, pendingUnstored: Boolean) {
        rowShown = on || pendingUnstored
        streak.reset()
    }

    fun shows(pendingUnstored: Boolean): Boolean = rowShown || pendingUnstored

    fun tapVersion(atMs: Long, on: Boolean): Boolean {
        if (on) {
            streak.reset()
            return false
        }
        if (!streak.register(atMs)) return false
        asking = true
        return true
    }

    fun changed(on: Boolean) {
        if (on) rowShown = true
    }

    fun confirmed(on: Boolean) {
        asking = false
        if (on) {
            unlocked += 1
            rowShown = true
        }
    }

    fun dismiss() {
        asking = false
    }
}

internal interface ShowerOverrideStorage {
    fun load(): Boolean
    fun save(on: Boolean)
}

internal class SecureShowerOverrideStore(private val secure: SecureStore) : ShowerOverrideStorage {
    override fun load(): Boolean =
        runCatching { secure.get(KEY)?.contentEquals(ON_VALUE) == true }.getOrDefault(false)

    override fun save(on: Boolean) {
        if (on) secure.put(KEY, ON_VALUE) else secure.remove(KEY)
    }

    companion object {
        private const val KEY = "shower.start.override"
        private val ON_VALUE = "allowsDebt".toByteArray(Charsets.UTF_8)
    }
}

/**
 * Fail-closed state for allowing a debt shower start: turning on requires persistence to succeed;
 * turning off takes effect in memory immediately and tracks unstored writes for retry.
 */
internal class ShowerStartOverrideController(private val storage: ShowerOverrideStorage) {
    var isOn: Boolean = runCatching { storage.load() }.getOrDefault(false)
        private set
    var turnOffUnstored: Boolean = false
        private set

    fun set(on: Boolean): Boolean {
        val stored = runCatching { storage.save(on) }.isSuccess
        if (on && !stored) return false
        isOn = on
        turnOffUnstored = if (on) false else !stored
        return stored
    }

    fun tryUnlock(input: String, digest: String = ShowerStartOverride.DIGEST): Boolean {
        if (!ShowerStartOverride.matches(input, digest)) return false
        return set(true)
    }
}
