package com.beamjason.xiaorichang.data

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.beamjason.xiaorichang.MainActivity
import com.beamjason.xiaorichang.security.SecureStore
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

internal data class CourseReminder(val due: Long, val start: Long, val courses: List<TimetableCourse>)

internal fun activeTimetable(context: Context): TimetableSnapshot? {
    val store = SecureStore(context)
    val account = SchoolSessionRenewer(SecureCredentialStore(store)).savedAccount()?.account ?: return null
    return TimetableStore(store).read(account)
}

internal fun nextCourseReminder(snapshot: TimetableSnapshot, settings: TimetablePreferences, atOrAfter: Long): CourseReminder? {
    val monday = settings.customFirstMonday ?: snapshot.firstMonday ?: return null
    val lead = settings.leadMinutes * 60_000L
    var next: Long? = null
    val group = mutableListOf<TimetableCourse>()
    for (lesson in snapshot.courses) {
        if (lesson.name in settings.exemptCourseNames) continue
        val bell = settings.periods.getOrNull(lesson.firstPeriod - 1) ?: continue
        for (week in lesson.weeks) {
            val start = SchoolCalendar.addDays(monday, (week - 1) * 7 + lesson.day - 1) + bell.start * 60_000L
            if (start - lead < atOrAfter) continue
            if (next == null || start < next) {
                next = start
                group.clear()
            }
            if (start == next) group.add(lesson)
        }
    }
    return next?.let { CourseReminder(it - lead, it, group.distinctBy(TimetableCourse::name)) }
}

object TimetableReminders {
    internal const val ACTION = "campus.timetable.REMIND"
    private const val CHANNEL = "timetable.reminders"
    private const val DUE = "due"
    private const val DELIVERED = "delivered"
    private const val NOTIFICATION_ID = 930

    private fun state(context: Context) = context.getSharedPreferences("timetable.alarms", Context.MODE_PRIVATE)
    private fun alarm(context: Context) = context.getSystemService(AlarmManager::class.java)
    private fun pending(context: Context) = PendingIntent.getBroadcast(context, 0,
        Intent(context, TimetableReminderReceiver::class.java).setAction(ACTION), PendingIntent.FLAG_IMMUTABLE)

    fun exactAllowed(context: Context): Boolean = Build.VERSION.SDK_INT < 31 || alarm(context).canScheduleExactAlarms()

    @Synchronized fun clear(context: Context) {
        alarm(context).cancel(pending(context))
        NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
        state(context).edit().remove(DUE).remove(DELIVERED).apply()
    }

    @Synchronized fun refresh(context: Context) {
        val prefs = state(context)
        val settings = TimetablePreferencesStore(context).read()
        val timetable = if (settings.reminderEnabled) runCatching { activeTimetable(context) }.getOrNull() else null
        val manager = alarm(context)
        val operation = pending(context)
        manager.cancel(operation)
        if (timetable == null) {
            NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
            prefs.edit().remove(DUE).remove(DELIVERED).apply()
            return
        }
        val now = System.currentTimeMillis()
        val oldDue = prefs.getLong(DUE, 0)
        val delivered = prefs.getLong(DELIVERED, 0)
        val start = if (oldDue in (now - settings.leadMinutes * 60_000L)..now && oldDue > delivered) oldDue else now
        val next = nextCourseReminder(timetable, settings, maxOf(start, delivered + 1))
        if (next == null) {
            prefs.edit().remove(DUE).apply()
            return
        }
        prefs.edit().putLong(DUE, next.due).commit()
        val trigger = maxOf(next.due, now + 1_000L)
        if (exactAllowed(context)) {
            try {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, operation)
                return
            } catch (_: SecurityException) {
                // The user can revoke exact alarm access between the check and scheduling.
            }
        }
        manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, operation)
    }

    @Synchronized fun deliver(context: Context) {
        val prefs = state(context)
        val now = System.currentTimeMillis()
        val due = prefs.getLong(DUE, 0)
        val settings = TimetablePreferencesStore(context).read()
        if (settings.reminderEnabled && due in 1..now && due > prefs.getLong(DELIVERED, 0)) {
            val current = runCatching { activeTimetable(context) }.getOrNull()?.let { nextCourseReminder(it, settings, due) }
            prefs.edit().putLong(DELIVERED, due).remove(DUE).commit()
            if (current?.due == due && current.start > now) {
                val names = current.courses.joinToString("、") { it.name }
                val times = SchoolCalendar.calendar(current.start)
                val time = bellTime(times.get(java.util.Calendar.HOUR_OF_DAY) * 60 + times.get(java.util.Calendar.MINUTE))
                notify(context, "课前提醒", "$time · $names", NOTIFICATION_ID)
            }
        }
        refresh(context)
    }

    fun test(context: Context): Boolean = notify(context, "课前提醒测试", "校日常可以发送课前通知。", 931)

    private fun notify(context: Context, title: String, text: String, id: Int): Boolean {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= 26) {
            val service = context.getSystemService(NotificationManager::class.java)
            service.createNotificationChannel(NotificationChannel(CHANNEL, "课前提醒", NotificationManager.IMPORTANCE_HIGH))
            if (service.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE) return false
        }
        val open = PendingIntent.getActivity(context, id, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(context, CHANNEL).setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title).setContentText(text).setContentIntent(open).setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setPriority(NotificationCompat.PRIORITY_HIGH).build()
        return try { manager.notify(id, notification); true } catch (_: SecurityException) { false }
    }
}

class TimetableReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val appContext = context.applicationContext
        val action = intent.action
        val pending = goAsync()
        try {
            executor.execute {
                try {
                    if (action == TimetableReminders.ACTION) TimetableReminders.deliver(appContext)
                    else TimetableReminders.refresh(appContext)
                } finally {
                    pending.finish()
                }
            }
        } catch (_: Throwable) {
            pending.finish()
        }
    }

    private companion object {
        val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "timetable-reminders").apply { isDaemon = true }
        }
    }
}
