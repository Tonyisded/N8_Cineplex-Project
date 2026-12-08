package com.nhom8.cineplex

import com.nhom8.cineplex.data.*
import com.nhom8.cineplex.model.*
import com.nhom8.cineplex.ui.CineplexViewModel
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.Json
import org.junit.*
import org.junit.Assert.*

@OptIn(ExperimentalCoroutinesApi::class)
class RecommendationsViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    @Before fun setup() { Dispatchers.setMain(dispatcher) }
    @After fun teardown() { Dispatchers.resetMain() }

    private fun sampleRecommendations(eligible: Boolean = true): PersonalizedRecommendations {
        if (!eligible) {
            return PersonalizedRecommendations(
                businessDate = "2026-12-08",
                serverTime = "2026-12-08T10:00:00.000Z",
                eligible = false,
                totalWatchedMovies = 0,
                movies = emptyList(),
            )
        }
        val m1 = MockMovies.all[0].copy(id = "rec-action-1", name = "Đấu Trường Sinh Tử", age = "T16", genre = "Hành động", soon = false, ratingScore = 9.2, ratingCount = 1200)
        val m2 = MockMovies.all[1].copy(id = "rec-family-1", name = "Trại Giam Hạnh Phúc", age = "T16", genre = "Gia đình", soon = false, ratingScore = 9.6, ratingCount = 8751)
        val m3 = MockMovies.all[2].copy(id = "rec-action-2", name = "Dune: Phần Hai", age = "T16", genre = "Hành động", soon = false, ratingScore = 8.9, ratingCount = 900)
        fun wrap(m: Movie, g: String, count: Int) = RecommendedMovieItem(
            item = DiscoverMovieItem(
                movie = m,
                genres = listOf(g),
                availability = "NOW_SHOWING",
                upcomingShowtimeCount = count,
                recommendationScore = m.ratingScore ?: 8.0,
            ),
            hotScore = (m.ratingScore ?: 8.0) + 0.5,
            soldSeats14d = 40,
        )
        return PersonalizedRecommendations(
            businessDate = "2026-12-08",
            serverTime = "2026-12-08T10:00:00.000Z",
            eligible = true,
            totalWatchedMovies = 9,
            movies = listOf(
                wrap(m2, "Gia đình", 14),
                wrap(m1, "Hành động", 43),
                wrap(m3, "Hành động", 9),
            ),
        )
    }

    private class FakeRecCatalog(
        var recPayload: PersonalizedRecommendations?,
        var failRec: Boolean = false,
        var recGate: CompletableDeferred<Unit>? = null,
    ) : CatalogRepository {
        var recCalls = 0
        override suspend fun dates() = listOf("2026-12-08")
        override suspend fun movies(date: String) = CatalogDay(emptyList(), emptyList(), "2026-12-08T10:00:00.000Z")
        override suspend fun comingSoon() = emptyList<Movie>()
        override suspend fun recommendations(): PersonalizedRecommendations? {
            recCalls++
            recGate?.let { withContext(NonCancellable) { it.await() } }
            if (failRec) error("Recommendations offline")
            return recPayload
        }
        override suspend fun movie(id: String) = MockMovies.all[0].copy(id = id)
        override suspend fun showtime(id: String) = MockCatalogRepository.showtime(id)
        override suspend fun showtimes(id: String, date: String) = ShowtimesResponse(date, emptyList(), "2026-12-08T10:00:00.000Z")
    }

    @Test fun recommendationsJsonContractCapsAtFiveAndFiltersNowShowingOnly() {
        val json = Json { ignoreUnknownKeys = true }
        val raw = """
            {
              "businessDate": "2026-12-08",
              "serverTime": "2026-12-08T10:00:00.000Z",
              "eligible": true,
              "totalWatchedMovies": 9,
              "movies": [
                { "id": "m1", "title": "Phim 1", "availability": "NOW_SHOWING", "upcomingShowtimeCount": 14, "ratingScore": 9.6, "ratingCount": 500, "hotScore": 10.5, "soldSeats14d": 80 },
                { "id": "m2", "title": "Phim 2", "availability": "NOW_SHOWING", "upcomingShowtimeCount": 12, "ratingScore": 9.1, "ratingCount": 400, "hotScore": 10.1, "soldSeats14d": 35 },
                { "id": "m-soon", "title": "Phim Sắp Chiếu", "availability": "COMING_SOON", "upcomingShowtimeCount": 0 },
                { "id": "m3", "title": "Phim 3", "availability": "NOW_SHOWING", "upcomingShowtimeCount": 9, "hotScore": 9.4, "soldSeats14d": 10 },
                { "id": "m2", "title": "Phim 2 trùng", "availability": "NOW_SHOWING", "upcomingShowtimeCount": 12, "hotScore": 10.1 },
                { "id": "m4", "title": "Phim 4", "availability": "NOW_SHOWING", "upcomingShowtimeCount": 8, "hotScore": 9.1, "soldSeats14d": 5 },
                { "id": "m5", "title": "Phim 5", "availability": "NOW_SHOWING", "upcomingShowtimeCount": 6, "hotScore": 8.9, "soldSeats14d": 2 },
                { "id": "m6", "title": "Phim 6 vượt giới hạn", "availability": "NOW_SHOWING", "upcomingShowtimeCount": 4, "hotScore": 8.5 }
              ]
            }
        """.trimIndent()
        val parsed = json.decodeFromString<PersonalizedRecommendationsResponse>(raw).toDomain()
        assertTrue(parsed.eligible)
        assertEquals(9, parsed.totalWatchedMovies)
        assertEquals(listOf("m1", "m2", "m3", "m4", "m5"), parsed.movies.map { it.movie.id })
        assertEquals(80, parsed.movies[0].soldSeats14d)
    }

    @Test fun recommendationsLoadOnSignInAndDiscardLateResponseAfterLogout() = runTest(dispatcher) {
        val catalog = FakeRecCatalog(sampleRecommendations(eligible = true))
        val vm = CineplexViewModel(MockAccountAdapter(MockAccountRepository()), catalog, { "2026-12-08" }, { 0L })
        vm.update(AuthForm(email = "user@cineplex.test", password = "123456"))
        vm.submit()
        advanceUntilIdle()

        assertEquals(1, catalog.recCalls)
        assertEquals(true, vm.recommendations?.eligible)
        assertEquals(3, vm.recommendations?.movies?.size)

        val gate = CompletableDeferred<Unit>()
        catalog.recGate = gate
        vm.refreshRecommendations(force = true)
        runCurrent()
        vm.logout()
        gate.complete(Unit)
        advanceUntilIdle()
        assertNull(vm.recommendations)
    }

    @Test fun coldStartAndSilentFailureKeepHomeClean() = runTest(dispatcher) {
        val catalog = FakeRecCatalog(sampleRecommendations(eligible = false))
        val vm = CineplexViewModel(MockAccountAdapter(MockAccountRepository()), catalog, { "2026-12-08" }, { 0L })
        vm.update(AuthForm(email = "user@cineplex.test", password = "123456"))
        vm.submit()
        advanceUntilIdle()

        assertEquals(false, vm.recommendations?.eligible)
        assertTrue(vm.recommendations?.movies.orEmpty().isEmpty())

        catalog.failRec = true
        vm.refreshRecommendations(force = true)
        advanceUntilIdle()
        assertEquals("", vm.catalogError)
        assertEquals("", vm.discoverError)
    }
}
