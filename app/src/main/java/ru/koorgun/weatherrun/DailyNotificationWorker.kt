package ru.koorgun.weatherrun

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.work.Worker
import androidx.work.WorkerParameters
import ru.koorgun.weatherrun.data.LocalDataRepository
import ru.koorgun.weatherrun.data.LocationStore
import ru.koorgun.weatherrun.data.NotificationSettingsStore
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

class DailyNotificationWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        try {
            val settings = NotificationSettingsStore(applicationContext)
            if (!settings.enabled) {
                cancelNotification(4101)
                cancelNotification(4102)
                return Result.success()
            }
            if (Build.VERSION.SDK_INT >= 33 &&
                applicationContext.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) return Result.success()

            val location = LocationStore(applicationContext).primary() ?: run {
                cancelNotification(4101); cancelNotification(4102)
                return Result.success()
            }
            val zoneName = SolarCalculator.timeZoneId(location.latitude, location.longitude) ?: run {
                cancelNotification(4101); cancelNotification(4102)
                return Result.success()
            }
            val zone = ZoneId.of(zoneName)
            val tomorrow = LocalDate.now(zone).plusDays(1)
            val dateLabel = tomorrow.format(DateTimeFormatter.ofPattern("d MMMM", Locale("ru")))

            val database = location.climateFile?.let { path ->
                runCatching { LocalDataRepository(applicationContext).loadClimate(path) }.getOrNull()
            }
            val day = database?.day(tomorrow.monthValue, tomorrow.dayOfMonth)
            if (day != null && listOf(day.tminMeanC, day.tmaxMeanC, day.precipitationMeanMm,
                    day.recordMinC, day.recordMaxC).any { it != null }) {
                val parts = ArrayList<String>()
                day.tminMeanC?.let { parts.add("ср. мин. ${format(it)} °C") }
                day.tmaxMeanC?.let { parts.add("ср. макс. ${format(it)} °C") }
                day.recordMinC?.let { parts.add("рекорд мин. ${format(it)} °C (${day.recordMinYear})") }
                day.recordMaxC?.let { parts.add("рекорд макс. ${format(it)} °C (${day.recordMaxYear})") }
                day.precipitationMeanMm?.let { parts.add("осадки ${format(it)} мм") }
                sendNotification(
                    4101,
                    "Погода • ${location.displayName} • $dateLabel",
                    parts.joinToString("; ")
                )
            } else {
                cancelNotification(4101)
            }

            val sun = SolarCalculator.forPoint(location.latitude, location.longitude, tomorrow)
            if (sun != null) {
                sendNotification(
                    4102,
                    "Солнце • ${location.displayName} • $dateLabel",
                    "Восход ${sun.sunrise}; закат ${sun.sunset}; день ${sun.dayLength}; ${sun.change} к предыдущему дню"
                )
            } else {
                cancelNotification(4102)
            }
        } catch (_: Exception) {
            // A failed daily run must not disable the next scheduled attempt.
        } finally {
            DailyNotificationScheduler.scheduleNext(applicationContext)
        }
        return Result.success()
    }

    private fun cancelNotification(id: Int) {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.cancel(id)
    }

    private fun format(value: Double): String = String.format(Locale("ru"), "%.1f", value)

    private fun sendNotification(id: Int, title: String, text: String) {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Ежедневные сводки STARожил", NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
        val intent = Intent(applicationContext, MainActivity::class.java)
        val pending = PendingIntent.getActivity(
            applicationContext, id, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = Notification.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        manager.notify(id, notification)
    }

    companion object {
        private const val CHANNEL_ID = "starozhil_daily"
    }
}
