package com.nhom8.cineplex

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.nhom8.cineplex.data.*
import com.nhom8.cineplex.model.*
import com.nhom8.cineplex.ui.CineplexViewModel
import com.nhom8.cineplex.ui.theme.CineplexMockTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class CccdAccountUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun legacyAccountShowsRedAlertAllowsPBlocksT18ThenDisplaysDobAndAgeAfterVerify() {
        val today = "2026-12-06"
        val pMovie = MockMovies.all[0].copy(id = "movie-p", name = "Phim Nhãn P", age = "P", soon = false)
        val t18Movie = MockMovies.all[1].copy(id = "movie-t18", name = "Phim Nhãn T18", age = "T18", soon = false)
        fun slot(movieId: String) = ShowtimeDto(
            "slot-$movieId", movieId, "fixture", "${today}T12:00:00.000Z", "${today}T14:00:00.000Z",
            "STANDARD_2D", "100000", "ACTIVE", AuditoriumDto("room", "Cinema 1", "STANDARD", 100, false), null, 50, 100
        )
        val catalog = object : CatalogRepository {
            override suspend fun dates() = listOf(today)
            override suspend fun comingSoon() = emptyList<Movie>()
            override suspend fun movie(id: String) = listOf(pMovie, t18Movie).first { it.id == id }
            override suspend fun movies(date: String) = CatalogDay(listOf(pMovie, t18Movie), listOf(slot(pMovie.id), slot(t18Movie.id)), "${today}T00:00:00.000Z")
            override suspend fun showtime(id: String) = ShowtimeResponse("${today}T00:00:00.000Z", slot(id.removePrefix("slot-")))
            override suspend fun showtimes(id: String, date: String) = ShowtimesResponse(date, listOf(slot(id)), "${today}T00:00:00.000Z")
        }
        val vm = CineplexViewModel(MockAccountAdapter(MockAccountRepository()), catalog, { today }, { 0L })
        compose.setContent { CineplexMockTheme { CineplexApp(vm) } }

        // Login as unverified legacy customer
        compose.runOnUiThread { vm.update(AuthForm(email = "legacy@cineplex.test", password = "123456")); vm.submit() }
        compose.waitUntil(10_000) { vm.screen == Screen.HOME && vm.filteredMovies.size == 2 }

        // Home banner + red alert dot on Account tab + T18 locked while P unlocked
        compose.onNodeWithTag("home-cccd-banner").assertExists()
        compose.onNodeWithTag("nav-account-alert", useUnmergedTree = true).assertExists()
        val movieList = compose.onNodeWithTag("movie-schedules")
        val lockBadge = hasText("Cần xác thực CCCD")
        movieList.performScrollToKey(pMovie.id)
        compose.onNodeWithText(pMovie.name).assertExists()
        compose.onNode(lockBadge and hasAnyAncestor(hasTestTag("movie-${pMovie.id}"))).assertDoesNotExist()
        movieList.performScrollToKey(t18Movie.id)
        val restrictedCard = hasTestTag("movie-locked-${t18Movie.id}") or hasTestTag("movie-${t18Movie.id}")
        compose.onNode(lockBadge and hasAnyAncestor(restrictedCard)).assertExists()

        // Navigate to Profile -> red-bordered alert card is visible, no DOB/Age yet
        compose.runOnUiThread { vm.account() }
        compose.waitUntil(5_000) { vm.screen == Screen.PROFILE }
        compose.onNodeWithTag("profile-cccd-alert").assertIsDisplayed()
        compose.onNodeWithTag("profile-cccd-verify-btn").assertIsDisplayed()
        compose.onNodeWithTag("profile-birth-date").assertDoesNotExist()
        compose.onNodeWithTag("profile-age").assertDoesNotExist()

        // Complete CCCD verification (born 2008-12-06 -> 18 years old on 2026-12-06)
        compose.runOnUiThread { vm.submitAccountCccd(CccdPayload("cccd-token-ui", "2008-12-06")) }
        compose.waitUntil(5_000) { vm.session?.needsCccdVerification == false }
        compose.runOnUiThread { vm.dismissNotice() }

        // Red card disappears; Ngày sinh & Độ tuổi appear!
        compose.onNodeWithTag("profile-cccd-alert").assertDoesNotExist()
        compose.onNodeWithTag("nav-account-alert", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("profile-birth-date").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("06/12/2008").assertExists()
        compose.onNodeWithTag("profile-age").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("18 tuổi").assertExists()
    }
}
