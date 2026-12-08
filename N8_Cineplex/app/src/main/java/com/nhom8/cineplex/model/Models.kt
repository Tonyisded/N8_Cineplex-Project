package com.nhom8.cineplex.model

import kotlinx.serialization.Serializable

enum class Role { CUSTOMER, STAFF, ADMIN }
enum class Screen { LOGIN, SIGNUP, VERIFY_EMAIL, STAFF, HOME, DETAIL, SHOWTIMES, SEAT_SUMMARY, SEAT_HANDOFF, ADMIN, PROFILE, VOUCHERS, TICKETS, STAFF_HOME }
data class Session(
    val name: String,
    val role: Role,
    val email: String,
    val id: String = "",
    val avatarUrl: String? = null,
    val emailVerifiedAt: String? = null,
    val hasPassword: Boolean = true,
    val birthDate: String? = null,
    val cccdVerifiedAt: String? = null,
    val age: Int? = null,
    val serverTime: String? = null,
) {
    val needsCccdVerification: Boolean
        get() = role == Role.CUSTOMER && (cccdVerifiedAt.isNullOrBlank() || birthDate.isNullOrBlank())
}
data class CccdPayload(val verificationToken: String, val birthDateIso: String) {
    override fun toString() = "CccdPayload(<redacted>)"
}
sealed interface MovieBookingAccess {
    data object Allowed : MovieBookingAccess
    data object NeedsCccd : MovieBookingAccess
    data class UnderAge(val requiredAge: Int, val currentAge: Int?) : MovieBookingAccess
}
data class AuthForm(val name: String = "", val email: String = "", val password: String = "", val confirm: String = "", val consent: Boolean = false) {
    override fun toString() = "AuthForm(name=$name, email=$email, password=<redacted>, confirm=<redacted>, consent=$consent)"
}

@Serializable
data class MovieReview(
    val id: String,
    val author: String,
    val score: Double? = null,
    val content: String,
    val tags: List<String> = emptyList(),
    val verifiedBuyer: Boolean = false,
    val likes: Int = 0,
    val createdAt: String? = null,
    val source: String = "MOMO",
)

@Serializable
data class EditorialReview(
    val title: String,
    val summary: String,
    val publishedAt: String? = null,
    val source: String = "MOMO",
)

data class Movie(
    val id: String,
    val name: String,
    val original: String,
    val year: Int,
    val genre: String,
    val minutes: Int,
    val age: String,
    val soon: Boolean,
    val poster: Int,
    val ratio: Float,
    val director: String,
    val cast: String,
    val description: String,
    val posterUrl: String? = null,
    val releaseDate: String? = null,
    val language: String? = null,
    val sourceUrl: String? = null,
    val trailerYoutubeId: String? = null,
    val ratingScore: Double? = null,
    val ratingCount: Int = 0,
    val verifiedRatingCount: Int = 0,
    val ratingSource: String? = null,
    val ratingSourceUrl: String? = null,
    val ratingTags: List<String> = emptyList(),
    val reviews: List<MovieReview> = emptyList(),
    val reviewCount: Int = 0,
    val editorialReview: EditorialReview? = null,
)

data class DiscoverMovieItem(
    val movie: Movie,
    val genres: List<String>,
    val availability: String,
    val upcomingShowtimeCount: Int,
    val nextShowtimeAt: String? = null,
    val recommendationScore: Double = 0.0,
    val recommendationBadge: String? = null,
    val featuredReviews: List<MovieReview> = emptyList(),
    val totalReviews: Int = 0,
)

data class DiscoverGenreGroup(
    val key: String,
    val label: String,
    val movieCount: Int,
    val ratedCount: Int,
    val movies: List<DiscoverMovieItem>,
)

data class DiscoverCatalog(
    val businessDate: String,
    val serverTime: String,
    val sourceName: String,
    val syncedAt: String? = null,
    val totalMovies: Int,
    val genres: List<DiscoverGenreGroup>,
)

data class RecommendedMovieItem(
    val item: DiscoverMovieItem,
    val hotScore: Double = 0.0,
    val soldSeats14d: Int = 0,
) {
    val movie: Movie get() = item.movie
}

data class PersonalizedRecommendations(
    val businessDate: String,
    val serverTime: String,
    val eligible: Boolean,
    val totalWatchedMovies: Int,
    val movies: List<RecommendedMovieItem>,
)

val classifiedAgeRatings = setOf("P", "K", "T13", "T16", "T18")
sealed interface LoginResult {
    data class Success(val session: Session) : LoginResult
    data object InvalidCredentials : LoginResult
    data object Forbidden : LoginResult
    data object StaffRequired : LoginResult
}
data class Notice(val title: String, val message: String, val account: Boolean = false)
