package ru.koorgun.weatherrun.data

import android.content.Context

class NotificationSettingsStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("notification_settings", Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = prefs.getBoolean("enabled", false)
        set(value) { prefs.edit().putBoolean("enabled", value).apply() }

    var hour: Int
        get() = prefs.getInt("hour", 8)
        set(value) { prefs.edit().putInt("hour", value.coerceIn(0, 23)).apply() }

    var minute: Int
        get() = prefs.getInt("minute", 0)
        set(value) { prefs.edit().putInt("minute", value.coerceIn(0, 59)).apply() }
}
