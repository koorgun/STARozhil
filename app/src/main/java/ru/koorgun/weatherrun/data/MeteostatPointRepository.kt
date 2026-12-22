package ru.koorgun.weatherrun.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.LocalDate
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.round

/**
 * Kotlin implementation of the exact Meteostat 1.6.8 Point + Daily path used by
 * tools/build_climate.py:
 * Point(lat, lon), Daily(point, start, end, model=False, flags=True), fetch().
 *
 * Source files are the v2 bulk station list, daily station CSV and daily map CSV.
 * No altitude is supplied to Point, so Meteostat disables temperature adaptation.
 */
class MeteostatPointRepository(private val root: File) {
    private val baseUrl = "https://bulk.meteostat.net/v2/"
    private val cacheDir = File(root, "meteostat").apply { mkdirs() }
    private var downloadedBytes = 0L
    private var deadlineMillis = 0L

    data class Result(
        val databaseFile: File,
        val stationIds: List<String>,
        val downloadedBytes: Long,
        val validObservationCounts: Map<String, Int>
    )

    private data class Station(
        val id: String,
        val name: String,
        val country: String?,
        val region: String?,
        val latitude: Double,
        val longitude: Double,
        val elevation: Double?,
        val dailyStart: LocalDate?,
        val dailyEnd: LocalDate?,
        val distance: Double
    )

    private data class DailyValues(
        var tmin: Double? = null,
        var tmax: Double? = null,
        var prcp: Double? = null
    )

    fun build(
        locationId: String,
        locationName: String,
        region: String?,
        latitude: Double,
        longitude: Double,
        startYear: Int,
        endYear: Int,
        altitudeMeters: Double? = null,
        forceRefresh: Boolean = false
    ): Result {
        // build_climate.py constructs Point(lat, lon), without an altitude.
        @Suppress("UNUSED_VARIABLE") val ignoredAltitude = altitudeMeters
        downloadedBytes = 0L
        deadlineMillis = System.currentTimeMillis() + 20L * 60L * 1000L
        require(locationId.matches(Regex("[A-Za-z0-9_-]{1,80}"))) { "Некорректный идентификатор точки." }
        require(endYear - startYear == 29) { "Период должен содержать ровно 30 полных лет." }
        require(latitude in -90.0..90.0 && longitude in -180.0..180.0) { "Некорректные координаты." }

        val start = LocalDate.of(startYear, 1, 1)
        val end = LocalDate.of(endYear, 12, 31)
        val allStations = loadStations(forceRefresh)
        val selected = selectStations(allStations, latitude, longitude, start, end)
        if (selected.isEmpty()) throw IOException("Meteostat не выбрал станции для этой точки.")

        // Meteostat Point(method="nearest") groups each date and takes the first
        // non-null value independently for each column, in selected-station order.
        val pointRows = HashMap<LocalDate, DailyValues>()
        for (station in selected) {
            val dailyFile = cachedFile("daily/${station.id}.csv.gz", forceRefresh)
            val mapFile = cachedFile("daily/${station.id}.map.csv.gz", forceRefresh)
            val flags = readMapFlags(mapFile, start, end)
            readDailyRows(dailyFile, start, end).forEach { (date, row) ->
                val rowFlags = flags[date] ?: return@forEach
                val target = pointRows.getOrPut(date) { DailyValues() }
                if (target.tmin == null && observed(row.getOrNull(2), rowFlags.getOrNull(2))) {
                    target.tmin = row.getOrNull(2).toFiniteDouble()
                }
                if (target.tmax == null && observed(row.getOrNull(3), rowFlags.getOrNull(3))) {
                    target.tmax = row.getOrNull(3).toFiniteDouble()
                }
                if (target.prcp == null && observed(row.getOrNull(4), rowFlags.getOrNull(4))) {
                    target.prcp = row.getOrNull(4).toFiniteDouble()
                }
            }
        }
        if (pointRows.values.none { it.tmin != null || it.tmax != null || it.prcp != null }) {
            throw IOException("Meteostat не вернул фактических суточных наблюдений за выбранный период.")
        }

        val calendar = LocalDate.of(2000, 1, 1)
        val records = JSONArray()
        var tminCount = 0
        var tmaxCount = 0
        var prcpCount = 0
        for (offset in 0..365) {
            val day = calendar.plusDays(offset.toLong())
            val lows = ArrayList<Pair<Int, Double>>()
            val highs = ArrayList<Pair<Int, Double>>()
            val rain = ArrayList<Pair<Int, Double>>()
            for (year in startYear..endYear) {
                val date = runCatching { LocalDate.of(year, day.monthValue, day.dayOfMonth) }.getOrNull() ?: continue
                val value = pointRows[date] ?: continue
                value.tmin?.let { lows.add(year to it) }
                value.tmax?.let { highs.add(year to it) }
                value.prcp?.let { rain.add(year to it) }
            }
            tminCount += lows.size
            tmaxCount += highs.size
            prcpCount += rain.size
            val record = JSONObject()
                .put("month", day.monthValue)
                .put("day", day.dayOfMonth)
            putMean(record, "tmin_mean_c", "tmin_years", lows)
            putMean(record, "tmax_mean_c", "tmax_years", highs)
            putMean(record, "prcp_mean_mm", "prcp_years", rain)
            putExtreme(record, "record_min_c", "record_min_year", lows, true)
            putExtreme(record, "record_max_c", "record_max_year", highs, false)
            records.put(record)
        }
        check(records.length() == 366 && records.getJSONObject(59).getInt("day") == 29)

        val rawDir = File(root, "climate/raw").apply { mkdirs() }
        val rawOutput = File(rawDir, "${locationId}.csv.gz")
        val rawTemp = File(rawDir, rawOutput.name + ".tmp")
        GZIPOutputStream(rawTemp.outputStream().buffered()).bufferedWriter(Charsets.UTF_8).use { writer ->
            writer.appendLine("date,tmin,tmax,prcp")
            var date = start
            while (!date.isAfter(end)) {
                val row = pointRows[date]
                if (row != null && (row.tmin != null || row.tmax != null || row.prcp != null)) {
                    writer.append(date.toString()).append(',')
                    writer.append(row.tmin?.toString() ?: "").append(',')
                    writer.append(row.tmax?.toString() ?: "").append(',')
                    writer.append(row.prcp?.toString() ?: "").append('\n')
                }
                date = date.plusDays(1)
            }
        }

        val stationIds = JSONArray()
        val stationDetails = JSONArray()
        selected.forEach { station ->
            stationIds.put(station.id)
            stationDetails.put(JSONObject()
                .put("id", station.id)
                .put("name", station.name)
                .put("country", station.country ?: JSONObject.NULL)
                .put("region", station.region ?: JSONObject.NULL)
                .put("latitude", station.latitude)
                .put("longitude", station.longitude)
                .put("elevation_m", station.elevation ?: JSONObject.NULL)
                .put("distance_m", station.distance)
                .put("daily_start", station.dailyStart?.toString() ?: JSONObject.NULL)
                .put("daily_end", station.dailyEnd?.toString() ?: JSONObject.NULL))
        }
        val source = JSONObject()
            .put("provider", "Meteostat")
            .put("library", "meteostat")
            .put("library_version", "1.6.8")
            .put("retrieval_method", "Point + Daily")
            .put("model_values_included", false)
            .put("algorithm_version", "meteostat-1.6.8-point-nearest")
            .put("station_ids", stationIds)
            .put("stations", stationDetails)
            .put("calculation", "arithmetic mean by calendar day; null values excluded per metric")
            .put("raw_observations_file", "climate/raw/${rawOutput.name}")

        val location = JSONObject()
            .put("id", locationId)
            .put("name", locationName)
            .put("latitude", latitude)
            .put("longitude", longitude)
        if (region != null) location.put("region", region)

        val database = JSONObject()
            .put("schema_version", 1)
            .put("location", location)
            .put("period", JSONObject()
                .put("start", start.toString())
                .put("end", end.toString())
                .put("years", 30))
            .put("source", source)
            .put("generated_at_utc", Instant.now().toString())
            .put("observation_counts", JSONObject()
                .put("tmin", tminCount)
                .put("tmax", tmaxCount)
                .put("prcp", prcpCount))
            .put("calendar_days", records)

        val outputDir = File(root, "climate").apply { mkdirs() }
        val output = File(outputDir, "${locationId}.json")
        val jsonTemp = File(outputDir, output.name + ".tmp")
        val backup = File(outputDir, output.name + ".bak")
        val rawBackup = File(rawDir, rawOutput.name + ".bak")
        jsonTemp.writeText(database.toString(), Charsets.UTF_8)
        var rawReplaced = false
        try {
            backup.delete()
            rawBackup.delete()
            if (output.exists()) Files.copy(output.toPath(), backup.toPath(), StandardCopyOption.REPLACE_EXISTING)
            if (rawOutput.exists()) Files.copy(rawOutput.toPath(), rawBackup.toPath(), StandardCopyOption.REPLACE_EXISTING)
            atomicReplace(rawTemp, rawOutput)
            rawReplaced = true
            atomicReplace(jsonTemp, output)
        } catch (error: Exception) {
            if (rawReplaced) {
                if (rawBackup.exists()) Files.copy(rawBackup.toPath(), rawOutput.toPath(), StandardCopyOption.REPLACE_EXISTING)
                else rawOutput.delete()
            }
            if (backup.exists()) Files.copy(backup.toPath(), output.toPath(), StandardCopyOption.REPLACE_EXISTING)
            else output.delete()
            throw IOException("Не удалось сохранить климатическую базу; предыдущая версия сохранена.", error)
        } finally {
            backup.delete()
            rawBackup.delete()
            rawTemp.delete()
            jsonTemp.delete()
        }

        return Result(
            output,
            selected.map { it.id },
            downloadedBytes,
            mapOf("tmin" to tminCount, "tmax" to tmaxCount, "prcp" to prcpCount)
        )
    }

    /** Mirrors Point.get_stations() in Meteostat 1.6.8, in the same operation order. */
    private fun selectStations(
        all: List<Station>,
        latitude: Double,
        longitude: Double,
        start: LocalDate,
        end: LocalDate
    ): List<Station> {
        val nearby = all.map { it.copy(distance = distanceMeters(latitude, longitude, it.latitude, it.longitude)) }
            .filter { it.distance <= 35_000.0 }
            .sortedBy { it.distance }

        // Point.__init__ has no altitude: mean elevation of the four nearest stations.
        val pointAltitude = nearby.take(4).mapNotNull { it.elevation }.average()
        if (!pointAltitude.isFinite()) return emptyList()

        val unfiltered = nearby.filter { it.elevation != null && abs(pointAltitude - it.elevation) <= 350.0 }
        // model=False always activates inventory(freq="daily", required=(start, end)).
        val inventory = nearby.filter { station ->
            station.dailyStart != null && station.dailyEnd != null &&
                !station.dailyStart.isAfter(start) &&
                !station.dailyEnd.plusDays(1).isBefore(end) &&
                station.elevation != null && abs(pointAltitude - station.elevation) <= 350.0
        }.toMutableList()

        if (inventory.size < 4) {
            val present = inventory.map { it.id }.toHashSet()
            unfiltered.filter { it.id !in present }
                .take(4 - inventory.size)
                .forEach { inventory.add(it) }
        }

        return inventory.map { station ->
            val score = (1.0 - station.distance / 35_000.0) * 0.6 +
                (1.0 - abs(pointAltitude - station.elevation!!) / 350.0) * 0.4
            station to score
        }.sortedByDescending { it.second }.take(4).map { it.first }
    }

    /** stations/slim.csv.gz has the 16 columns declared by Stations._columns. */
    private fun loadStations(force: Boolean): List<Station> {
        val file = cachedFile("stations/slim.csv.gz", force)
        val result = ArrayList<Station>()
        readGzipLines(file).forEach { line ->
            val fields = csv(line)
            if (fields.size < 16) return@forEach
            val lat = fields[6].toFiniteDouble() ?: return@forEach
            val lon = fields[7].toFiniteDouble() ?: return@forEach
            result.add(
                Station(
                    id = fields[0],
                    name = fields[1],
                    country = fields[2].nullableText(),
                    region = fields[3].nullableText(),
                    latitude = lat,
                    longitude = lon,
                    elevation = fields[8].toFiniteDouble(),
                    dailyStart = fields[12].toDate(),
                    dailyEnd = fields[13].toDate(),
                    distance = 0.0
                )
            )
        }
        if (result.isEmpty()) throw IOException("Meteostat вернул пустой или некорректный stations/slim.csv.gz.")
        return result
    }

    /** Daily._columns: date,tavg,tmin,tmax,prcp,snow,wdir,wspd,wpgt,pres,tsun. */
    private fun readDailyRows(file: File, start: LocalDate, end: LocalDate): Map<LocalDate, List<String>> {
        val result = LinkedHashMap<LocalDate, List<String>>()
        readGzipLines(file).forEach { line ->
            val fields = csv(line)
            val date = fields.getOrNull(0).toDate() ?: return@forEach
            if (date >= start && date <= end) result[date] = fields
        }
        return result
    }

    private fun readMapFlags(file: File, start: LocalDate, end: LocalDate): Map<LocalDate, List<String>> {
        val result = HashMap<LocalDate, List<String>>()
        readGzipLines(file).forEach { line ->
            val fields = csv(line)
            val date = fields.getOrNull(0).toDate() ?: return@forEach
            if (date >= start && date <= end) result[date] = fields
        }
        return result
    }

    // TimeSeries._filter_model(): drop a metric if its flag is missing or contains "G".
    private fun observed(value: String?, flag: String?): Boolean {
        return value.toFiniteDouble() != null && flag.nullableText()?.contains("G") == false
    }

    private fun putMean(target: JSONObject, meanKey: String, yearsKey: String, values: List<Pair<Int, Double>>) {
        val mean = if (values.isEmpty()) JSONObject.NULL else round(values.map { it.second }.average() * 100.0) / 100.0
        target.put(meanKey, mean)
        target.put(yearsKey, values.map { it.first }.distinct().size)
    }

    private fun putExtreme(
        target: JSONObject,
        valueKey: String,
        yearKey: String,
        values: List<Pair<Int, Double>>,
        minimum: Boolean
    ) {
        if (values.isEmpty()) {
            target.put(valueKey, JSONObject.NULL).put(yearKey, JSONObject.NULL)
            return
        }
        val extreme = if (minimum) values.minOf { it.second } else values.maxOf { it.second }
        val year = values.filter { it.second == extreme }.minOf { it.first }
        target.put(valueKey, round(extreme * 100.0) / 100.0).put(yearKey, year)
    }

    private fun cachedFile(relativePath: String, force: Boolean): File {
        val target = File(cacheDir, relativePath)
        // The station inventory is shipped in the APK and is static. A manual
        // climate refresh must not discard it and try to download it again.
        if (relativePath == "stations/slim.csv.gz" && target.isFile && isValidGzip(target)) {
            return target
        }
        val fresh = target.isFile && target.length() > 0L &&
            System.currentTimeMillis() - target.lastModified() < 24L * 60L * 60L * 1000L
        if (!force && fresh && isValidGzip(target)) return target
        if (target.exists()) target.delete()
        target.parentFile?.mkdirs()

        // Preserve incomplete downloads between attempts. Daily station files
        // can be large; resuming avoids restarting from byte zero after a brief
        // mobile-network interruption.
        val temp = File(target.parentFile, target.name + ".download")
        var lastError: Exception? = null
        for (attempt in 1..6) {
            if (System.currentTimeMillis() >= deadlineMillis) {
                throw IOException("Превышено время загрузки данных Meteostat.")
            }
            val offset = if (temp.isFile) temp.length() else 0L
            val connection = (URL(baseUrl + relativePath).openConnection() as HttpURLConnection).apply {
                connectTimeout = 30_000
                readTimeout = 120_000
                requestMethod = "GET"
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "STARozhil-Android/1.0.7")
                setRequestProperty("Accept-Encoding", "identity")
                if (offset > 0L) setRequestProperty("Range", "bytes=$offset-")
            }
            try {
                val status = connection.responseCode
                if (status == 416) {
                    if (isValidGzip(temp)) {
                        atomicReplace(temp, target)
                        return target
                    }
                    temp.delete()
                    throw IOException("Meteostat отклонил продолжение загрузки $relativePath; повторяю загрузку с начала.")
                }
                if (status != HttpURLConnection.HTTP_OK && status != HttpURLConnection.HTTP_PARTIAL) {
                    throw IOException("Meteostat HTTP $status: $relativePath")
                }

                val append = status == HttpURLConnection.HTTP_PARTIAL
                if (append) {
                    val contentRange = connection.getHeaderField("Content-Range")
                    if (offset == 0L || contentRange?.startsWith("bytes $offset-") != true) {
                        temp.delete()
                        throw IOException("Meteostat вернул некорректный диапазон при загрузке $relativePath.")
                    }
                } else if (offset > 0L) {
                    // The server ignored Range and returned the complete file.
                    temp.delete()
                }

                connection.inputStream.use { input ->
                    java.io.FileOutputStream(temp, append).buffered(64 * 1024).use { output ->
                        input.copyTo(output, 64 * 1024)
                    }
                }
                if (!isValidGzip(temp)) {
                    // Do not resume a cleanly terminated but invalid response:
                    // its byte boundary cannot be trusted.
                    temp.delete()
                    throw IOException("Meteostat передал неполный или повреждённый gzip: $relativePath")
                }
                downloadedBytes += temp.length()
                atomicReplace(temp, target)
                return target
            } catch (error: Exception) {
                lastError = error
                if (error.message?.contains("Meteostat HTTP 404") == true) {
                    temp.delete()
                    throw IOException("Meteostat не предоставил файл $relativePath.", error)
                }
                if (attempt == 6) break
                try { Thread.sleep(attempt * 2000L) } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw IOException("Загрузка прервана.", error)
                }
            } finally {
                connection.disconnect()
            }
        }
        throw IOException("Не удалось загрузить $relativePath после 6 попыток: ${lastError?.message}", lastError)
    }

    private fun atomicReplace(temp: File, target: File) {
        try {
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: Exception) {
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun isValidGzip(file: File): Boolean = runCatching {
        if (!file.isFile || file.length() < 20L) return@runCatching false
        GZIPInputStream(file.inputStream().buffered()).use { input ->
            val buffer = ByteArray(16 * 1024)
            while (input.read(buffer) >= 0) Unit
        }
        true
    }.getOrDefault(false)

    private fun readGzipLines(file: File): List<String> {
        val result = ArrayList<String>()
        GZIPInputStream(file.inputStream().buffered()).bufferedReader(Charsets.UTF_8).useLines { lines ->
            lines.forEach { if (it.isNotBlank()) result.add(it) }
        }
        return result
    }

    private fun csv(line: String): List<String> {
        val result = ArrayList<String>()
        val field = StringBuilder()
        var quoted = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            when {
                ch == '"' && quoted && i + 1 < line.length && line[i + 1] == '"' -> { field.append('"'); i++ }
                ch == '"' -> quoted = !quoted
                ch == ',' && !quoted -> { result.add(field.toString()); field.setLength(0) }
                else -> field.append(ch)
            }
            i++
        }
        result.add(field.toString())
        return result
    }

    private fun String?.toFiniteDouble(): Double? =
        this?.trim()?.takeIf { it.isNotEmpty() }?.toDoubleOrNull()?.takeIf { it.isFinite() }

    private fun String?.nullableText(): String? =
        this?.trim()?.takeIf { it.isNotEmpty() && it.lowercase(Locale.ROOT) !in setOf("nan", "none", "null", "na", "n/a", "#n/a") }

    private fun String?.toDate(): LocalDate? =
        this.nullableText()?.let { runCatching { LocalDate.parse(it.take(10)) }.getOrNull() }

    private fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val radius = 6_371_000.0
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dp = Math.toRadians(lat2 - lat1)
        val dl = Math.toRadians(lon2 - lon1)
        val arch = sin(dp / 2.0) * sin(dp / 2.0) + cos(p1) * cos(p2) * sin(dl / 2.0) * sin(dl / 2.0)
        return radius * 2.0 * asin(sqrt(arch))
    }
}
