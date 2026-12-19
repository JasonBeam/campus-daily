package com.beamjason.xiaorichang.widget

import android.content.Context
import com.beamjason.xiaorichang.data.AppTheme
import com.beamjason.xiaorichang.data.BalanceCache
import com.beamjason.xiaorichang.data.SchoolSessionRenewer
import com.beamjason.xiaorichang.data.SecureCredentialStore
import com.beamjason.xiaorichang.data.ThemeStore
import com.beamjason.xiaorichang.data.readCampus
import com.beamjason.xiaorichang.net.CampusConfig
import com.beamjason.xiaorichang.security.SecureStore
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale

enum class WidgetFreshness {
    NEVER,
    FIRST_READ,
    FRESH,
    STALE,
    EXPIRED;

    val opensLogin: Boolean get() = this == NEVER || this == EXPIRED
}

data class CampusWidgetSnapshot(
    val theme: AppTheme,
    val freshness: WidgetFreshness,
    val cardNumber: String?,
    val powerNumber: String?,
    val powerUnit: String = "度",
    val powerLow: Boolean,
    val dailyAverageText: String?,
    val powerBalanceText: String?,
    val dormLabel: String,
    val wideUpdatedText: String?,
    val compactTopStamp: String?,
    val wideStaleLead: String?,
    val compactStaleLead: String?
) {
    val configured: Boolean get() = freshness != WidgetFreshness.NEVER
    val sessionExpired: Boolean get() = freshness == WidgetFreshness.EXPIRED
    val showsMediumHairline: Boolean
        get() = freshness in setOf(WidgetFreshness.FRESH, WidgetFreshness.STALE, WidgetFreshness.EXPIRED)
}

object CampusWidgetReader {
    private const val PREFS_NAME = "campus.widget.prefs"
    private const val KEY_SESSION_EXPIRED = "widget.session_expired"
    private const val KEY_SYNC_FAILED = "widget.sync_failed"

    // Align with iOS ReminderLines default threshold (10 kWh).
    private const val POWER_LOW_THRESHOLD = 10.0
    private const val STALE_AFTER_MS = 2L * 3600L * 1000L

    fun load(context: Context, nowMs: Long = System.currentTimeMillis()): CampusWidgetSnapshot {
        val appCtx = context.applicationContext
        val theme = ThemeStore(appCtx).theme.value
        val secure = SecureStore(appCtx)

        val settings = runCatching {
            secure.get("app.settings.v2")?.let { JSONObject(it.toString(Charsets.UTF_8)) }
        }.getOrNull()
        val campus = runCatching {
            settings?.getJSONObject("campus")?.let(::readCampus)
        }.getOrNull() ?: CampusConfig()

        if (!campus.configured && !(campus.isBleAmmeter && campus.meterId.isNotBlank())) {
            return CampusWidgetSnapshot(
                theme = theme,
                freshness = WidgetFreshness.NEVER,
                cardNumber = null,
                powerNumber = null,
                powerLow = false,
                dailyAverageText = null,
                powerBalanceText = null,
                dormLabel = "",
                wideUpdatedText = null,
                compactTopStamp = null,
                wideStaleLead = null,
                compactStaleLead = null
            )
        }

        val cache = runCatching {
            secure.get("campus.balance-cache")?.let { BalanceCache.read(JSONObject(it.toString(Charsets.UTF_8))) }
        }.getOrNull()?.takeIf { it.owner == campus.owner } ?: BalanceCache(owner = campus.owner)

        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val sessionExpired = prefs.getBoolean(KEY_SESSION_EXPIRED, false)
        val lastSyncFailed = prefs.getBoolean(KEY_SYNC_FAILED, false)
        val hasSavedPassword = runCatching {
            val saved = SchoolSessionRenewer(SecureCredentialStore(secure)).savedAccount()
            !saved?.password.isNullOrEmpty()
        }.getOrDefault(false)

        return buildSnapshot(
            theme = theme,
            campus = campus,
            cache = cache,
            sessionExpired = sessionExpired,
            lastSyncFailed = lastSyncFailed,
            hasSavedPassword = hasSavedPassword,
            nowMs = nowMs
        )
    }

    internal fun buildSnapshot(
        theme: AppTheme,
        campus: CampusConfig,
        cache: BalanceCache,
        sessionExpired: Boolean,
        lastSyncFailed: Boolean,
        hasSavedPassword: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ): CampusWidgetSnapshot {
        if (!campus.configured && !(campus.isBleAmmeter && campus.meterId.isNotBlank())) {
            return CampusWidgetSnapshot(
                theme = theme,
                freshness = WidgetFreshness.NEVER,
                cardNumber = null,
                powerNumber = null,
                powerLow = false,
                dailyAverageText = null,
                powerBalanceText = null,
                dormLabel = "",
                wideUpdatedText = null,
                compactTopStamp = null,
                wideStaleLead = null,
                compactStaleLead = null
            )
        }

        val cardNum = cache.card?.trim()?.toDoubleOrNull()
        val cardText = cardNum?.let { formatYuanPlain(it) } ?: cache.card?.trim()?.takeIf { it.isNotEmpty() }

        val powerUnit: String
        val powerText: String?
        val dailyAverageText: String?
        val powerBalanceText: String?
        val powerLowMetric: Double?
        if (campus.isBleAmmeter) {
            val bleBalNum = cache.power?.balance?.trim()?.toDoubleOrNull()
            powerText = bleBalNum?.let { formatYuanPlain(it) }
                ?: cache.power?.balance?.trim()?.takeIf { it.isNotEmpty() }
            powerUnit = "元"
            dailyAverageText = null
            powerBalanceText = null
            powerLowMetric = bleBalNum
        } else {
            val powerNum = cache.power?.remaining?.trim()?.toDoubleOrNull()
            powerText = powerNum?.let { formatKwh(it) }
                ?: cache.power?.remaining?.trim()?.takeIf { it.isNotEmpty() }
            powerUnit = "度"
            val dailyNum = cache.power?.yesterday?.trim()?.toDoubleOrNull()
            dailyAverageText = dailyNum?.let { formatKwh(it) }
            val powerBalNum = cache.power?.balance?.trim()?.toDoubleOrNull()
            powerBalanceText = powerBalNum?.let { formatYuanPlain(it) }
            powerLowMetric = powerNum
        }

        val shownTimestamp = shownUpdatedMs(cache, cardText != null, powerText != null)
        val latestTimestamp = maxOf(cache.cardAt, cache.powerAt)

        val freshness = resolveFreshness(
            hasCardOrPower = cardText != null || powerText != null,
            sessionExpired = sessionExpired,
            lastSyncFailed = lastSyncFailed,
            hasSavedPassword = hasSavedPassword,
            latestAtMs = latestTimestamp,
            nowMs = nowMs
        )

        val powerLow = freshness != WidgetFreshness.EXPIRED &&
            powerLowMetric != null && powerLowMetric < POWER_LOW_THRESHOLD

        val wideUpdated = shownTimestamp.takeIf { it > 0L }?.let { formatRelativeUpdate(it, nowMs) }
        val compactStamp = shownTimestamp.takeIf { it > 0L }?.let { formatDayOrClock(it, nowMs) }
        val wideLead = shownTimestamp.takeIf { it > 0L }?.let { formatStamp(it, nowMs) }
        val resolvedDormLabel = campus.dorm.ifBlank {
            campus.bleMeterName.ifBlank { cache.power?.room.orEmpty() }
        }

        return CampusWidgetSnapshot(
            theme = theme,
            freshness = freshness,
            cardNumber = cardText,
            powerNumber = powerText,
            powerUnit = powerUnit,
            powerLow = powerLow,
            dailyAverageText = dailyAverageText,
            powerBalanceText = powerBalanceText,
            dormLabel = resolvedDormLabel,
            wideUpdatedText = wideUpdated,
            compactTopStamp = compactStamp,
            wideStaleLead = wideLead,
            compactStaleLead = compactStamp
        )
    }

    internal fun resolveFreshness(
        hasCardOrPower: Boolean,
        sessionExpired: Boolean,
        lastSyncFailed: Boolean,
        hasSavedPassword: Boolean,
        latestAtMs: Long,
        nowMs: Long
    ): WidgetFreshness {
        if (sessionExpired) return WidgetFreshness.EXPIRED
        if (!hasCardOrPower) return WidgetFreshness.FIRST_READ
        if (lastSyncFailed) return WidgetFreshness.STALE
        if (latestAtMs <= 0L || nowMs < latestAtMs) return WidgetFreshness.STALE
        if (!hasSavedPassword && nowMs - latestAtMs > STALE_AFTER_MS) return WidgetFreshness.STALE
        return WidgetFreshness.FRESH
    }

    internal fun shownUpdatedMs(cache: BalanceCache, hasCard: Boolean, hasPower: Boolean): Long {
        val candidates = buildList {
            if (hasCard && cache.cardAt > 0L) add(cache.cardAt)
            if (hasPower && cache.powerAt > 0L) add(cache.powerAt)
        }
        return candidates.minOrNull() ?: maxOf(cache.cardAt, cache.powerAt)
    }

    fun markSessionExpired(context: Context, expired: Boolean) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_SESSION_EXPIRED, expired)
            .apply { if (!expired) putBoolean(KEY_SYNC_FAILED, false) }
            .apply()
    }

    fun markSyncFailed(context: Context, failed: Boolean) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_SYNC_FAILED, failed)
            .apply()
    }

    fun formatClock(timestampMs: Long): String {
        val cal = Calendar.getInstance().apply { timeInMillis = timestampMs }
        return String.format(Locale.US, "%d:%02d", cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE))
    }

    fun formatDayOrClock(timestampMs: Long, nowMs: Long = System.currentTimeMillis()): String {
        if (timestampMs <= 0L) return ""
        val nowCal = Calendar.getInstance().apply { timeInMillis = nowMs }
        val targetCal = Calendar.getInstance().apply { timeInMillis = timestampMs }
        if (isSameDay(nowCal, targetCal)) return formatClock(timestampMs)
        if (isYesterday(nowCal, targetCal)) return "昨天"
        return "${targetCal.get(Calendar.MONTH) + 1}月${targetCal.get(Calendar.DAY_OF_MONTH)}日"
    }

    fun formatStamp(timestampMs: Long, nowMs: Long = System.currentTimeMillis()): String {
        if (timestampMs <= 0L) return ""
        val nowCal = Calendar.getInstance().apply { timeInMillis = nowMs }
        val targetCal = Calendar.getInstance().apply { timeInMillis = timestampMs }
        val clock = formatClock(timestampMs)
        if (isSameDay(nowCal, targetCal)) return clock
        if (isYesterday(nowCal, targetCal)) return "昨天 $clock"
        return "${targetCal.get(Calendar.MONTH) + 1}月${targetCal.get(Calendar.DAY_OF_MONTH)}日 $clock"
    }

    fun formatRelativeUpdate(timestampMs: Long, nowMs: Long = System.currentTimeMillis()): String {
        if (timestampMs <= 0L) return "等待同步"
        return "${formatStamp(timestampMs, nowMs)} 更新"
    }

    private fun isSameDay(a: Calendar, b: Calendar): Boolean =
        a.get(Calendar.YEAR) == b.get(Calendar.YEAR) &&
            a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)

    private fun isYesterday(nowCal: Calendar, targetCal: Calendar): Boolean {
        val yesterday = (nowCal.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -1) }
        return isSameDay(yesterday, targetCal)
    }

    private fun formatYuanPlain(value: Double): String = String.format(Locale.US, "%.2f", value)

    private fun formatKwh(value: Double): String {
        val oneDec = String.format(Locale.US, "%.1f", value)
        return if (oneDec.endsWith(".0")) oneDec.dropLast(2) else oneDec
    }
}
