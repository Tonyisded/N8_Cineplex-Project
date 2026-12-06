package com.nhom8.cineplex.data

import com.nhom8.cineplex.R
import com.nhom8.cineplex.model.Movie

data class CastMember(val name: String, val role: String, val portrait: Int)

object DetailSchedule {
    data class SampleFilmMeta(val releaseDate: String?, val rating: String?, val reviewCount: String?, val trailerYoutubeId: String?)
    fun filmMeta(movie: Movie) = SampleFilmMeta(movie.releaseDate, null, null, movie.trailerYoutubeId)
    val duneCast = listOf(
        CastMember("Timothée Chalamet", "Paul Atreides", R.drawable.detail_timothee),
        CastMember("Zendaya", "Chani", R.drawable.detail_zendaya),
        CastMember("Rebecca Ferguson", "Jessica", R.drawable.detail_rebecca)
    )
    fun isDune(movie: Movie) = movie.id == "dune" || movie.original.equals("Dune: Part Two", ignoreCase = true) ||
        (movie.name.contains("Dune", ignoreCase = true) && (movie.name.contains("Phần hai", ignoreCase = true) || movie.name.contains("Part Two", ignoreCase = true)))
    fun ageLimit(movie: Movie): Int? = Regex("^T(\\d+)$").matchEntire(movie.age)?.groupValues?.get(1)?.toIntOrNull()
    fun upcomingReleaseNotice(movie: Movie, today: String): String? {
        val release = movie.releaseDate?.takeIf { it > today } ?: return null
        val shown = runCatching { displayCalendarDate(release) }.getOrNull() ?: return null
        return "Phim khởi chiếu $shown — lịch chiếu sẽ được cập nhật."
    }
}

/** Converts the six digit ICAO date of birth read from DG1 into an age on the screening date. */
object CitizenIdAge {
    fun ageAt(birthYYMMDD: String, screeningDate: String): Int? = runCatching {
        require(Regex("\\d{6}").matches(birthYYMMDD))
        val dateFormat = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).apply {
            timeZone = java.util.TimeZone.getTimeZone("UTC")
            isLenient = false
        }
        val screeningDateParsed = dateFormat.parse(screeningDate) ?: return null
        require(dateFormat.format(screeningDateParsed) == screeningDate)
        val screening = java.util.GregorianCalendar(java.util.TimeZone.getTimeZone("UTC")).apply { time = screeningDateParsed }
        val yy = birthYYMMDD.substring(0, 2).toInt()
        val month = birthYYMMDD.substring(2, 4).toInt()
        val day = birthYYMMDD.substring(4, 6).toInt()
        val candidates = (screening.get(java.util.Calendar.YEAR) / 100 - 1..screening.get(java.util.Calendar.YEAR) / 100 + 1)
            .mapNotNull { century -> runCatching {
                java.util.GregorianCalendar(java.util.TimeZone.getTimeZone("UTC")).apply {
                    isLenient = false
                    clear()
                    set(century * 100 + yy, month - 1, day)
                }.time
            }.getOrNull() }
            .filter { !it.after(screening.time) }
        val birth = candidates.maxOrNull() ?: return null
        val birthCal = java.util.GregorianCalendar(java.util.TimeZone.getTimeZone("UTC")).apply { time = birth }
        var age = screening.get(java.util.Calendar.YEAR) - birthCal.get(java.util.Calendar.YEAR)
        val birthdayNotReached = screening.get(java.util.Calendar.MONTH) < birthCal.get(java.util.Calendar.MONTH) ||
            (screening.get(java.util.Calendar.MONTH) == birthCal.get(java.util.Calendar.MONTH) && screening.get(java.util.Calendar.DAY_OF_MONTH) < birthCal.get(java.util.Calendar.DAY_OF_MONTH))
        if (birthdayNotReached) age--
        age.takeIf { it in 0..120 }
    }.getOrNull()
}
