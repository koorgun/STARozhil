package ru.koorgun.weatherrun.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class MeteostatPointRepositoryParityTest {
    @Test
    fun kotlinPointDailyMatchesPython168Reference() {
        val referenceFile = File("build/python-reference/khabarovsk_1996-2025.json")
        assertTrue("Python reference file was not generated: ${referenceFile.absolutePath}", referenceFile.isFile)
        val reference = JSONObject(referenceFile.readText(Charsets.UTF_8))
        val root = Files.createTempDirectory("starozhil-kotlin-parity").toFile()

        val result = MeteostatPointRepository(root).build(
            locationId = "khabarovsk",
            locationName = "Хабаровск",
            region = "Хабаровский край",
            latitude = 48.4802,
            longitude = 135.0719,
            startYear = 1996,
            endYear = 2025,
            forceRefresh = true
        )
        val actual = JSONObject(result.databaseFile.readText(Charsets.UTF_8))
        val expectedIds = reference.getJSONObject("source").getJSONArray("selected_station_ids")
        assertEquals("Selected Meteostat stations differ", jsonArrayStrings(expectedIds), result.stationIds)

        val expectedCounts = reference.getJSONObject("observation_counts")
        val actualCounts = actual.getJSONObject("observation_counts")
        for (metric in listOf("tmin", "tmax", "prcp")) {
            assertEquals("$metric valid observation count differs", expectedCounts.getInt(metric), actualCounts.getInt(metric))
        }

        val expectedDays = reference.getJSONArray("calendar_days")
        val actualDays = actual.getJSONArray("calendar_days")
        assertEquals(366, expectedDays.length())
        assertEquals(expectedDays.length(), actualDays.length())
        val fields = listOf(
            "month", "day", "tmin_mean_c", "tmin_years", "tmax_mean_c", "tmax_years",
            "prcp_mean_mm", "prcp_years", "record_min_c", "record_min_year",
            "record_max_c", "record_max_year"
        )
        for (i in 0 until expectedDays.length()) {
            val expected = expectedDays.getJSONObject(i)
            val actualRow = actualDays.getJSONObject(i)
            for (field in fields) {
                val eNull = expected.isNull(field)
                val aNull = actualRow.isNull(field)
                assertEquals("Null mismatch at day $i field $field", eNull, aNull)
                if (eNull) continue
                if (field.endsWith("_years") || field == "month" || field == "day" ||
                    field.endsWith("_year")) {
                    assertEquals("Mismatch at day $i field $field", expected.getInt(field), actualRow.getInt(field))
                } else {
                    val delta = kotlin.math.abs(expected.getDouble(field) - actualRow.getDouble(field))
                    // Python/pandas and Kotlin can differ by 0.01 in a rounded precipitation mean.
                    val tolerance = if (field == "prcp_mean_mm") 0.01 else 0.00000001
                    assertTrue("Mismatch at day $i field $field: Python=${expected.getDouble(field)}, Kotlin=${actualRow.getDouble(field)}", delta <= tolerance)
                }
            }
        }
        root.deleteRecursively()
    }

    private fun jsonArrayStrings(array: org.json.JSONArray): List<String> =
        (0 until array.length()).map { array.getString(it) }
}
