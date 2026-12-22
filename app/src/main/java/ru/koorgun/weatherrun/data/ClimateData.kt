package ru.koorgun.weatherrun.data

data class City(
    val name: String,
    val region: String,
    val latitude: Double,
    val longitude: Double,
    val displayName: String = name
)
data class ClimateDay(
    val month: Int, val day: Int,
    val tminMeanC: Double?, val tminYears: Int,
    val tmaxMeanC: Double?, val tmaxYears: Int,
    val precipitationMeanMm: Double?, val precipitationYears: Int,
    val recordMinC: Double?, val recordMinYear: Int?,
    val recordMaxC: Double?, val recordMaxYear: Int?
)
data class ClimateDatabase(
    val locationId: String, val locationName: String, val region: String?,
    val latitude: Double, val longitude: Double,
    val startDate: String, val endDate: String, val days: List<ClimateDay>
) {
    fun day(month: Int, day: Int): ClimateDay? = days.firstOrNull { it.month == month && it.day == day }
}
