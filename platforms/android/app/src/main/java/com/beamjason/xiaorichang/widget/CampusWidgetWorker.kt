package com.beamjason.xiaorichang.widget

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.beamjason.xiaorichang.data.BalanceCache
import com.beamjason.xiaorichang.data.RenewOutcome
import com.beamjason.xiaorichang.data.SchoolSessionRenewer
import com.beamjason.xiaorichang.data.SecureCredentialStore
import com.beamjason.xiaorichang.data.TimetableCalendar
import com.beamjason.xiaorichang.data.WaterSettings
import com.beamjason.xiaorichang.data.json
import com.beamjason.xiaorichang.data.readCampus
import com.beamjason.xiaorichang.net.CampusClient
import com.beamjason.xiaorichang.net.CampusConfig
import com.beamjason.xiaorichang.net.CampusSessionExpiredException
import com.beamjason.xiaorichang.security.SecureStore
import kotlinx.coroutines.sync.Mutex
import org.json.JSONObject
import java.util.concurrent.TimeUnit

object WidgetRefreshGate {
    val mutex = Mutex()
}

class CampusWidgetWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        if (!WidgetRefreshGate.mutex.tryLock()) return Result.success()
        try {
            val secure = SecureStore(applicationContext)
            val settings = runCatching {
                secure.get("app.settings.v2")?.let { JSONObject(it.toString(Charsets.UTF_8)) }
            }.getOrNull() ?: return Result.success()

            val campus = runCatching { readCampus(settings.getJSONObject("campus")) }.getOrNull()
                ?: return Result.success()
            val water = runCatching { WaterSettings.read(settings.getJSONObject("water")) }.getOrNull()
                ?: WaterSettings()
            if (!campus.configured) return Result.success()

            val api = CampusClient()
            val renewer = SchoolSessionRenewer(SecureCredentialStore(secure), campusClient = api)

            suspend fun <T> callWithRenew(current: CampusConfig, block: suspend (CampusConfig) -> T): Pair<CampusConfig, T> {
                return try {
                    current to block(current)
                } catch (_: CampusSessionExpiredException) {
                    when (val out = renewer.renewSession(current, { current }) { fresh ->
                        val merged = fresh.copy(
                            dorm = fresh.dorm.ifBlank { current.dorm },
                            buildingId = fresh.buildingId.ifBlank { current.buildingId },
                            meterId = fresh.meterId.ifBlank { current.meterId },
                            portalDormAddress = fresh.portalDormAddress.ifBlank { current.portalDormAddress },
                            bleMeterName = fresh.bleMeterName.ifBlank { current.bleMeterName }
                        )
                        secure.put("app.settings.v2", JSONObject().put("campus", merged.json()).put("water", water.json()).toString().toByteArray())
                    }) {
                        is RenewOutcome.Renewed -> out.campus to block(out.campus)
                        is RenewOutcome.Failed -> throw out.error
                        RenewOutcome.NeedsLogin -> throw CampusSessionExpiredException()
                    }
                }
            }

            var activeCampus = campus
            var cache = runCatching {
                secure.get("campus.balance-cache")?.let { BalanceCache.read(JSONObject(it.toString(Charsets.UTF_8))) }
            }.getOrNull()?.takeIf { it.owner == campus.owner } ?: BalanceCache(owner = campus.owner)

            try {
                val (used, card) = callWithRenew(activeCampus) { api.balance(it) }
                activeCampus = used
                cache = cache.copy(owner = activeCampus.owner, card = card, cardAt = System.currentTimeMillis(), cardOwner = activeCampus.cardOwner)

                if (activeCampus.buildingId.isNotBlank() && !activeCampus.isBleAmmeter) {
                    val (_, power) = callWithRenew(activeCampus) { api.electricity(it) }
                    cache = cache.copy(owner = activeCampus.owner, power = power, powerAt = System.currentTimeMillis())
                }

                secure.put("campus.balance-cache", cache.json().toString().toByteArray())
                CampusWidgetReader.markSyncFailed(applicationContext, false)
                CampusWidgetReader.markSessionExpired(applicationContext, false)
            } catch (_: CampusSessionExpiredException) {
                CampusWidgetReader.markSessionExpired(applicationContext, true)
            } catch (_: Exception) {
                // Keep cached values on transient network errors, mark stale so footer hints refresh
                CampusWidgetReader.markSyncFailed(applicationContext, true)
            } finally {
                runCatching { TimetableCalendar.refresh(applicationContext) }
                CampusAppWidgetProvider.requestUpdate(applicationContext)
            }
            return Result.success()
        } finally {
            WidgetRefreshGate.mutex.unlock()
        }
    }

    companion object {
        private const val WORK_NAME = "campus_widget_periodic_refresh"
        private const val IMMEDIATE_WORK_NAME = "campus_widget_immediate_refresh"

        fun schedule(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val request = PeriodicWorkRequestBuilder<CampusWidgetWorker>(30, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }

        fun triggerNow(context: Context) {
            val request = OneTimeWorkRequestBuilder<CampusWidgetWorker>().build()
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                IMMEDIATE_WORK_NAME,
                ExistingWorkPolicy.KEEP,
                request
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context.applicationContext).cancelUniqueWork(WORK_NAME)
        }
    }
}
