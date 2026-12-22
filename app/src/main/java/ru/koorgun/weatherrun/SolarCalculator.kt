package ru.koorgun.weatherrun

import us.dustinj.timezonemap.TimeZoneMap
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.tan

data class SunResult(
    val sunrise: String,
    val sunset: String,
    val dayLength: String,
    val change: String
)

object SolarCalculator {
    private val timeFormat = DateTimeFormatter.ofPattern("HH:mm")
    private val zoneCache = ConcurrentHashMap<String, ZoneId>()

    fun timeZoneId(latitude: Double, longitude: Double): String? = resolveZone(latitude, longitude)?.id

    fun forPoint(latitude: Double, longitude: Double, date: LocalDate): SunResult? {
        if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return null
        val zone = resolveZone(latitude, longitude) ?: return null
        val rise = eventInstant(latitude, longitude, date, zone, true)
        val set = eventInstant(latitude, longitude, date, zone, false)
        val previous = daylightMinutes(latitude, longitude, date.minusDays(1), zone)
        if (rise == null || set == null) {
            val polarDaylight = polarDaylightMinutes(latitude, longitude, date) ?: return null
            val delta = previous?.let { polarDaylight - it }
            val change = formatChange(delta)
            val state = if (polarDaylight == 1440) "Полярный день" else "Полярная ночь"
            return SunResult(state, state, duration(polarDaylight), change)
        }
        val today = Duration.between(rise, set).toMinutes().toInt()
        if (today < 0) return null
        val delta = previous?.let { today - it }
        val change = formatChange(delta)
        return SunResult(
            rise.format(timeFormat),
            set.format(timeFormat),
            duration(today),
            change
        )
    }

    private fun resolveZone(latitude: Double, longitude: Double): ZoneId? {
        val key = "${"%.5f".format(Locale.US, latitude)}:${"%.5f".format(Locale.US, longitude)}"
        zoneCache[key]?.let { return it }
        return try {
            val south = (latitude - 0.25).coerceAtLeast(-90.0)
            val north = (latitude + 0.25).coerceAtMost(90.0)
            val west = (longitude - 0.25).coerceAtLeast(-180.0)
            val east = (longitude + 0.25).coerceAtMost(180.0)
            if (south >= north || west >= east) return null
            val map = TimeZoneMap.forRegion(south, west, north, east)
            val zoneName = map.getOverlappingTimeZone(latitude, longitude)?.zoneId ?: return null
            ZoneId.of(zoneName).also { zoneCache[key] = it }
        } catch (_: Exception) {
            null
        }
    }

    private fun daylightMinutes(lat: Double, lon: Double, date: LocalDate, zone: ZoneId): Int? {
        val rise = eventInstant(lat, lon, date, zone, true)
        val set = eventInstant(lat, lon, date, zone, false)
        if (rise == null || set == null) return polarDaylightMinutes(lat, lon, date)
        return Duration.between(rise, set).toMinutes().toInt().takeIf { it >= 0 }
    }

    private fun polarDaylightMinutes(latitude: Double, longitude: Double, date: LocalDate): Int? {
        val riseCos = solarCosHour(latitude, longitude, date, true)
        val setCos = solarCosHour(latitude, longitude, date, false)
        return when {
            riseCos < -1.0 && setCos < -1.0 -> 1440
            riseCos > 1.0 && setCos > 1.0 -> 0
            else -> null
        }
    }

    private fun formatChange(delta: Int?): String {
        if (delta == null) return "Нет данных"
        val sign = when {
            delta > 0 -> "+"
            delta < 0 -> "−"
            else -> ""
        }
        return "$sign${duration(kotlin.math.abs(delta))}"
    }

    private fun solarCosHour(latitude: Double, longitude: Double, date: LocalDate, sunrise: Boolean): Double {
        val n = date.dayOfYear.toDouble()
        val longitudeHour = longitude / 15.0
        val t = n + ((if (sunrise) 6.0 else 18.0) - longitudeHour) / 24.0
        val meanAnomaly = 0.9856 * t - 3.289
        val trueLongitude = normalize(
            meanAnomaly + 1.916 * sin(rad(meanAnomaly)) +
                0.020 * sin(2 * rad(meanAnomaly)) + 282.634
        )
        val sinDeclination = 0.39782 * sin(rad(trueLongitude))
        val cosDeclination = cos(kotlin.math.asin(sinDeclination))
        val denominator = cosDeclination * cos(rad(latitude))
        if (kotlin.math.abs(denominator) < 1e-12) {
            return if (sinDeclination * sin(rad(latitude)) > 0) -2.0 else 2.0
        }
        return (cos(rad(90.833)) - sinDeclination * sin(rad(latitude))) / denominator
    }

    private fun eventInstant(
        latitude: Double,
        longitude: Double,
        date: LocalDate,
        zone: ZoneId,
        sunrise: Boolean
    ): ZonedDateTime? {
        val utcMinutes = solarUtcMinutes(latitude, longitude, date, sunrise) ?: return null
        val candidates = (-1L..1L).map { offset ->
            date.atStartOfDay(ZoneOffset.UTC)
                .plusMinutes(utcMinutes.toLong() + offset * 1440L)
                .withZoneSameInstant(zone)
        }.filter { it.toLocalDate() == date }
        return if (sunrise) candidates.minByOrNull { it.toInstant() }
        else candidates.maxByOrNull { it.toInstant() }
    }

    private fun duration(minutes: Int): String = "${minutes / 60} ч ${minutes % 60} мин"

    // NOAA sunrise/sunset approximation; UTC event date is resolved against the location's IANA zone.
    private fun solarUtcMinutes(latitude: Double, longitude: Double, date: LocalDate, sunrise: Boolean): Double? {
        val n = date.dayOfYear.toDouble()
        val longitudeHour = longitude / 15.0
        val t = n + ((if (sunrise) 6.0 else 18.0) - longitudeHour) / 24.0
        val meanAnomaly = 0.9856 * t - 3.289
        val trueLongitude = normalize(
            meanAnomaly + 1.916 * sin(rad(meanAnomaly)) +
                0.020 * sin(2 * rad(meanAnomaly)) + 282.634
        )
        var rightAscension = Math.toDegrees(kotlin.math.atan(0.91764 * tan(rad(trueLongitude))))
        rightAscension = normalize(rightAscension)
        rightAscension += floor(trueLongitude / 90.0) * 90.0 -
            floor(rightAscension / 90.0) * 90.0
        rightAscension /= 15.0
        val sinDeclination = 0.39782 * sin(rad(trueLongitude))
        val cosDeclination = cos(kotlin.math.asin(sinDeclination))
        val cosHour = (cos(rad(90.833)) - sinDeclination * sin(rad(latitude))) /
            (cosDeclination * cos(rad(latitude)))
        if (cosHour > 1.0 || cosHour < -1.0) return null
        val hourAngle = if (sunrise) 360.0 - Math.toDegrees(acos(cosHour))
        else Math.toDegrees(acos(cosHour))
        val localMeanTime = hourAngle / 15.0 + rightAscension - 0.06571 * t - 6.622
        var utcHours = (localMeanTime - longitudeHour) % 24.0
        if (utcHours < 0) utcHours += 24.0
        return utcHours * 60.0
    }

    private fun rad(degrees: Double) = degrees * PI / 180.0
    private fun normalize(value: Double): Double = ((value % 360.0) + 360.0) % 360.0
}
