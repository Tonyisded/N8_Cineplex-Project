package com.nhom8.cineplex.data

import com.nhom8.cineplex.R
import com.nhom8.cineplex.model.Movie

data class CastMember(val name: String, val role: String, val portrait: Int)

object DetailSchedule {
    data class SampleFilmMeta(
        val releaseDate: String?,
        val rating: String?,
        val reviewCount: String?,
        val ratingSource: String?,
        val trailerYoutubeId: String?,
    )
    fun filmMeta(movie: Movie): SampleFilmMeta {
        val rating = movie.ratingScore?.takeIf { it > 0.0 && movie.ratingCount > 0 }
            ?.let { "${formatRatingScore(it)}/10" }
        val reviewCount = when {
            rating == null -> null
            movie.verifiedRatingCount > 0 ->
                "${formatRatingCount(movie.ratingCount)} đánh giá · ${formatRatingCount(movie.verifiedRatingCount)} đã mua vé"
            else -> "${formatRatingCount(movie.ratingCount)} đánh giá"
        }
        return SampleFilmMeta(
            releaseDate = movie.releaseDate,
            rating = rating,
            reviewCount = reviewCount,
            ratingSource = movie.ratingSource?.takeIf { it.isNotBlank() },
            trailerYoutubeId = movie.trailerYoutubeId,
        )
    }
    val duneCast = listOf(
        CastMember("Timothée Chalamet", "Paul Atreides", R.drawable.detail_timothee),
        CastMember("Zendaya", "Chani", R.drawable.detail_zendaya),
        CastMember("Rebecca Ferguson", "Jessica", R.drawable.detail_rebecca)
    )
    fun isDune(movie: Movie) = movie.id == "dune" || movie.original.equals("Dune: Part Two", ignoreCase = true) ||
        (movie.name.contains("Dune", ignoreCase = true) && (movie.name.contains("Phần hai", ignoreCase = true) || movie.name.contains("Part Two", ignoreCase = true)))
    fun ageLimit(movie: Movie): Int? = Regex("^T(\\d+)$").matchEntire(movie.age.trim().uppercase())?.groupValues?.get(1)?.toIntOrNull()
    fun requiresCccd(movie: Movie): Boolean = !movie.age.trim().equals("P", ignoreCase = true)
    fun upcomingReleaseNotice(movie: Movie, today: String): String? {
        val release = movie.releaseDate?.takeIf { it > today } ?: return null
        val shown = runCatching { displayCalendarDate(release) }.getOrNull() ?: return null
        return "Phim khởi chiếu $shown — lịch chiếu sẽ được cập nhật."
    }
}

/** Date of birth resolution and UTC+7 calendar age calculation matching backend age-policy.ts. */
object CitizenIdAge {
    private fun validDateIso(year: Int, month: Int, day: Int): String? = runCatching {
        if (month !in 1..12 || day !in 1..31) return null
        val iso = "%04d-%02d-%02d".format(java.util.Locale.ROOT, year, month, day)
        calendarDateMillis(iso)
        iso
    }.getOrNull()

    fun ageOnDate(birthDateIso: String, currentDateIso: String): Int? = runCatching {
        calendarDateMillis(birthDateIso)
        calendarDateMillis(currentDateIso)
        val by = birthDateIso.substring(0, 4).toInt()
        val bm = birthDateIso.substring(5, 7).toInt()
        val bd = birthDateIso.substring(8, 10).toInt()
        val cy = currentDateIso.substring(0, 4).toInt()
        val cm = currentDateIso.substring(5, 7).toInt()
        val cd = currentDateIso.substring(8, 10).toInt()
        var age = cy - by
        if (cm < bm || (cm == bm && cd < bd)) age--
        age.takeIf { it in 0..120 }
    }.getOrNull()

    fun resolveBirthDateIso(
        birthYYMMDD: String,
        sex: String?,
        docNumber: String?,
        optionalData1: String?,
        todayVietnamIso: String = vietnamDate(),
    ): String? = runCatching {
        require(Regex("\\d{6}").matches(birthYYMMDD))
        calendarDateMillis(todayVietnamIso)
        val yy = birthYYMMDD.substring(0, 2).toInt()
        val yyText = birthYYMMDD.substring(0, 2)
        val month = birthYYMMDD.substring(2, 4).toInt()
        val day = birthYYMMDD.substring(4, 6).toInt()
        val normalizedSex = sex?.uppercase(java.util.Locale.ROOT)?.take(1)

        fun tryCentury(gChar: Char, expectedYy: String): String? {
            if (!gChar.isDigit() || expectedYy != yyText) return null
            val g = gChar.digitToInt()
            if (normalizedSex == "M" && g % 2 != 0) return null
            if (normalizedSex == "F" && g % 2 != 1) return null
            return validDateIso(1900 + (g / 2) * 100 + yy, month, day)
        }

        val cleanDoc = docNumber?.replace("<", "")?.trim()
        val optMatch = optionalData1?.trim()?.let { Regex("^(\\d{12})(?:<<\\d|<{0,3})$").matchEntire(it) }
        val id12 = optMatch?.groupValues?.get(1)?.takeIf { cleanDoc.isNullOrBlank() || it.endsWith(cleanDoc) }
        var resolved = id12?.let { tryCentury(it[3], it.substring(4, 6)) }
        if (resolved == null && cleanDoc != null && Regex("^\\d{9}$").matches(cleanDoc)) {
            resolved = tryCentury(cleanDoc[0], cleanDoc.substring(1, 3))
        }
        if (resolved == null) {
            val currentCentury = todayVietnamIso.substring(0, 4).toInt() / 100
            resolved = (currentCentury - 2..currentCentury)
                .mapNotNull { c -> validDateIso(c * 100 + yy, month, day) }
                .filter { it <= todayVietnamIso }
                .maxOrNull()
        }
        resolved?.takeIf { it <= todayVietnamIso && ageOnDate(it, todayVietnamIso) != null }
    }.getOrNull()

    /** Legacy helper kept for compatibility and unit tests converting YYMMDD DOB on a reference date. */
    fun ageAt(birthYYMMDD: String, referenceDateIso: String): Int? =
        resolveBirthDateIso(birthYYMMDD, null, null, null, referenceDateIso)?.let { ageOnDate(it, referenceDateIso) }
}
