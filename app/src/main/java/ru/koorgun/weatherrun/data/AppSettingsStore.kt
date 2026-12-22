package ru.koorgun.weatherrun.data

import android.content.Context

class AppSettingsStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("app_settings", Context.MODE_PRIVATE)

    var annualPromptYear: Int
        get() = prefs.getInt("annual_prompt_year", 0)
        set(value) { prefs.edit().putInt("annual_prompt_year", value).apply() }

    var annualDeclinedYear: Int
        get() = prefs.getInt("annual_declined_year", 0)
        set(value) { prefs.edit().putInt("annual_declined_year", value).apply() }

    var currentOnlyUpdateYear: Int
        get() = prefs.getInt("current_only_update_year", 0)
        set(value) { prefs.edit().putInt("current_only_update_year", value).apply() }

    fun reminderYear(locationId: String): Int = prefs.getInt("stale_reminder_$locationId", 0)
    fun markReminder(locationId: String, year: Int) {
        prefs.edit().putInt("stale_reminder_$locationId", year).apply()
    }

    fun saveTransferStats(locationId: String, bytes: Long, millis: Long) {
        prefs.edit()
            .putLong("transfer_bytes_$locationId", bytes)
            .putLong("transfer_millis_$locationId", millis)
            .apply()
    }

    fun lastTransferBytes(locationId: String): Long = prefs.getLong("transfer_bytes_$locationId", 0L)
    fun lastTransferMillis(locationId: String): Long = prefs.getLong("transfer_millis_$locationId", 0L)
}
