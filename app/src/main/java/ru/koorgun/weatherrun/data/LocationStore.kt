package ru.koorgun.weatherrun.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class SavedLocation(
    val id: String,
    val name: String,
    val region: String?,
    val latitude: Double,
    val longitude: Double,
    val climateFile: String?,
    val source: String
) {
    val displayName: String get() = if (region.isNullOrBlank()) name else "$name ($region)"
}

class LocationStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("saved_locations", Context.MODE_PRIVATE)

    fun initialize() {
        if (prefs.getBoolean(KEY_INITIALIZED, false)) return
        val khabarovsk = SavedLocation(
            "khabarovsk", "Хабаровск", "Хабаровский край",
            48.4802, 135.0719, "asset:data/khabarovsk_1996-2025.json", "default"
        )
        persist(listOf(khabarovsk))
        prefs.edit()
            .putString(KEY_PRIMARY, khabarovsk.id)
            .putString(KEY_CURRENT, khabarovsk.id)
            .putBoolean(KEY_INITIALIZED, true)
            .apply()
    }

    fun all(): List<SavedLocation> {
        val raw = prefs.getString(KEY_ITEMS, "[]") ?: "[]"
        val array = runCatching { JSONArray(raw) }.getOrElse { JSONArray() }
        return buildList {
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                add(
                    SavedLocation(
                        item.optString("id"),
                        item.optString("name"),
                        item.optString("region").takeIf { it.isNotBlank() },
                        item.optDouble("latitude", Double.NaN),
                        item.optDouble("longitude", Double.NaN),
                        item.optString("climate_file").takeIf { it.isNotBlank() },
                        item.optString("source", "manual")
                    )
                )
            }
        }.filter { it.id.isNotBlank() && it.latitude.isFinite() && it.longitude.isFinite() }
    }

    fun current(): SavedLocation? = all().firstOrNull { it.id == prefs.getString(KEY_CURRENT, null) }
        ?: primary()

    fun primary(): SavedLocation? = all().firstOrNull { it.id == prefs.getString(KEY_PRIMARY, null) }
        ?: all().firstOrNull()

    fun primaryId(): String? = prefs.getString(KEY_PRIMARY, null)
    fun currentId(): String? = prefs.getString(KEY_CURRENT, null)

    fun add(location: SavedLocation) {
        val items = all().filterNot { it.id == location.id } + location
        persist(items)
        if (primaryId() == null) prefs.edit().putString(KEY_PRIMARY, location.id).apply()
        if (currentId() == null) prefs.edit().putString(KEY_CURRENT, location.id).apply()
    }

    fun setCurrent(id: String) {
        if (all().any { it.id == id }) prefs.edit().putString(KEY_CURRENT, id).apply()
    }

    fun setPrimary(id: String) {
        if (all().any { it.id == id }) prefs.edit().putString(KEY_PRIMARY, id).apply()
    }

    fun rename(id: String, name: String) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        persist(all().map { if (it.id == id) it.copy(name = clean) else it })
    }

    fun setClimateFile(id: String, path: String) {
        persist(all().map { if (it.id == id) it.copy(climateFile = path) else it })
    }

    fun delete(id: String): SavedLocation? {
        val old = all()
        val removed = old.firstOrNull { it.id == id } ?: return null
        val remaining = old.filterNot { it.id == id }
        persist(remaining)
        if (primaryId() == id) prefs.edit().putString(KEY_PRIMARY, remaining.firstOrNull()?.id).apply()
        if (currentId() == id) {
            val next = remaining.firstOrNull { it.id == primaryId() } ?: remaining.firstOrNull()
            prefs.edit().putString(KEY_CURRENT, next?.id).apply()
        }
        return removed
    }

    fun nextGpsName(): String {
        val index = prefs.getInt(KEY_GPS_COUNTER, 0)
        prefs.edit().putInt(KEY_GPS_COUNTER, index + 1).apply()
        val alphabet = "АБВГДЕЖЗИЙКЛМНОПРСТУФХЦЧШЩЪЫЬЭЮЯ"
        var value = index.coerceAtLeast(0)
        val letters = StringBuilder()
        do {
            val digit = value % alphabet.length
            letters.append(alphabet[digit])
            value = value / alphabet.length - 1
        } while (value >= 0)
        return "Место ${letters.reverse()}"
    }

    private fun persist(items: List<SavedLocation>) {
        val array = JSONArray()
        items.forEach { location ->
            val item = JSONObject()
                .put("id", location.id)
                .put("name", location.name)
                .put("latitude", location.latitude)
                .put("longitude", location.longitude)
                .put("source", location.source)
            if (location.region != null) item.put("region", location.region)
            if (location.climateFile != null) item.put("climate_file", location.climateFile)
            array.put(item)
        }
        prefs.edit().putString(KEY_ITEMS, array.toString()).apply()
    }

    companion object {
        private const val KEY_ITEMS = "items"
        private const val KEY_PRIMARY = "primary_id"
        private const val KEY_CURRENT = "current_id"
        private const val KEY_GPS_COUNTER = "gps_counter"
        private const val KEY_INITIALIZED = "initialized"
    }
}
