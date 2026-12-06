package com.nhom8.cineplex.model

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
data class CccdPayload(val dg1: String, val sod: String, val birthDateIso: String) {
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
data class Movie(val id: String, val name: String, val original: String, val year: Int, val genre: String, val minutes: Int, val age: String, val soon: Boolean, val poster: Int, val ratio: Float, val director: String, val cast: String, val description: String, val posterUrl: String? = null, val releaseDate: String? = null, val language: String? = null, val sourceUrl: String? = null, val trailerYoutubeId: String? = null)
val classifiedAgeRatings = setOf("P", "K", "T13", "T16", "T18")
sealed interface LoginResult {
    data class Success(val session: Session) : LoginResult
    data object InvalidCredentials : LoginResult
    data object Forbidden : LoginResult
    data object StaffRequired : LoginResult
}
data class Notice(val title: String, val message: String, val account: Boolean = false)
