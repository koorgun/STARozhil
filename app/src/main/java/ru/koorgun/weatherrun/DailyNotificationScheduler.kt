package ru.koorgun.weatherrun

import android.content.Context
import android.app.NotificationManager
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import ru.koorgun.weatherrun.data.LocationStore
import ru.koorgun.weatherrun.data.NotificationSettingsStore
import java.time.Duration
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

object DailyNotificationScheduler {
    private const val UNIQUE_WORK = "starozhil-daily-notifications"
    private val executor = Executors.newSingleThreadExecutor()

    fun schedule(context: Context) = scheduleInternal(context, fromWorker = false)

    fun scheduleNext(context: Context) = scheduleInternal(context, fromWorker = true)

    fun cancel(context: Context) {
        val app = context.applicationContext
        WorkManager.getInstance(app).cancelUniqueWork(UNIQUE_WORK)
        val notifications = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notifications.cancel(4101)
        notifications.cancel(4102)
    }

    private fun scheduleInternal(context: Context, fromWorker: Boolean) {
        val app = context.applicationContext
        val settings = NotificationSettingsStore(app)
        if (!settings.enabled) {
            cancel(app)
            return
        }
        executor.execute {
            val manager = WorkManager.getInstance(app)
            val location = LocationStore(app).primary() ?: run {
                manager.cancelUniqueWork(UNIQUE_WORK)
                return@execute
            }
            val zoneName = SolarCalculator.timeZoneId(location.latitude, location.longitude) ?: run {
                manager.cancelUniqueWork(UNIQUE_WORK)
                return@execute
            }
            val zone = runCatching { ZoneId.of(zoneName) }.getOrNull() ?: run {
                manager.cancelUniqueWork(UNIQUE_WORK)
                return@execute
            }
            val now = ZonedDateTime.now(zone)
            var next = now.withHour(settings.hour).withMinute(settings.minute).withSecond(0).withNano(0)
            if (!next.isAfter(now)) next = next.plusDays(1)
            val delay = Duration.between(now, next).toMillis().coerceAtLeast(0L)
            val request = OneTimeWorkRequestBuilder<DailyNotificationWorker>()
                .setInitialDelay(delay, TimeUnit.MILLISECONDS)
                .build()
            if (fromWorker) {
                manager.enqueueUniqueWork(UNIQUE_WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
            } else {
                runCatching { manager.cancelUniqueWork(UNIQUE_WORK).result.get() }
                manager.enqueueUniqueWork(UNIQUE_WORK, ExistingWorkPolicy.KEEP, request)
            }
        }
    }
}
