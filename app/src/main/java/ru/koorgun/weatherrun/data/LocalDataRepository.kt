package ru.koorgun.weatherrun.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class LocalDataRepository(context: Context) {
    private val appContext = context.applicationContext

    fun loadCities(): List<City> {
        val json = JSONArray(appContext.assets.open("data/cities_ru.json").bufferedReader().use { it.readText() })
        val cities = buildList {
            for (i in 0 until json.length()) {
                val item = json.getJSONObject(i)
                add(City(item.getString("name"), item.getString("region"),
                    item.getDouble("lat"), item.getDouble("lon")))
            }
        }
        val nameCounts = cities.groupingBy { it.name }.eachCount()
        return cities.map { city ->
            city.copy(displayName = if ((nameCounts[city.name] ?: 0) > 1) "${city.name} (${city.region})" else city.name)
        }.sortedWith(compareBy<City> { it.name.lowercase() }.thenBy { it.region.lowercase() })
    }

    fun loadClimate(fileName: String = "asset:data/khabarovsk_1996-2025.json"): ClimateDatabase {
        val jsonText = if (fileName.startsWith("asset:")) {
            appContext.assets.open(fileName.removePrefix("asset:")).bufferedReader().use { it.readText() }
        } else {
            File(appContext.filesDir, fileName).readText(Charsets.UTF_8)
        }
        return parseClimate(jsonText)
    }

    private fun parseClimate(jsonText: String): ClimateDatabase {
        val root = JSONObject(jsonText)
        require(root.getInt("schema_version") == 1) { "Unsupported climate database schema" }
        val location = root.getJSONObject("location")
        val period = root.getJSONObject("period")
        val source = root.getJSONObject("source")
        require(!source.getBoolean("model_values_included")) { "Climate database must contain observations only" }
        val rows = root.getJSONArray("calendar_days")
        val days = buildList {
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                add(ClimateDay(
                    month = row.getInt("month"), day = row.getInt("day"),
                    tminMeanC = row.nullableDouble("tmin_mean_c"), tminYears = row.getInt("tmin_years"),
                    tmaxMeanC = row.nullableDouble("tmax_mean_c"), tmaxYears = row.getInt("tmax_years"),
                    precipitationMeanMm = row.nullableDouble("prcp_mean_mm"), precipitationYears = row.getInt("prcp_years"),
                    recordMinC = row.nullableDouble("record_min_c"), recordMinYear = row.nullableInt("record_min_year"),
                    recordMaxC = row.nullableDouble("record_max_c"), recordMaxYear = row.nullableInt("record_max_year")
                ))
            }
        }
        require(days.size == 366) { "Expected 366 calendar-day records, got ${days.size}" }
        require(days.any { it.month == 2 && it.day == 29 }) { "Leap day is missing" }
        return ClimateDatabase(
            locationId = location.getString("id"), locationName = location.getString("name"),
            region = location.optString("region").takeIf { it.isNotBlank() },
            latitude = location.getDouble("latitude"), longitude = location.getDouble("longitude"),
            startDate = period.getString("start"), endDate = period.getString("end"), days = days
        )
    }

    private fun JSONObject.nullableDouble(key: String): Double? = if (isNull(key)) null else getDouble(key)
    private fun JSONObject.nullableInt(key: String): Int? = if (isNull(key)) null else getInt(key)
}
