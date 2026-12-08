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
class DiscoverViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    @Before fun setup() { Dispatchers.setMain(dispatcher) }
    @After fun teardown() { Dispatchers.resetMain() }

    private fun sampleDiscover(): DiscoverCatalog {
        val prisonReview = MovieReview(
            id = "momo-101",
            author = "Tất Vĩnh An",
            score = 10.0,
            content = "Phim hay, diễn viên đóng tự nhiên và rất cảm động.",
            tags = listOf("Đáng xem", "Hài hước"),
            verifiedBuyer = true,
            likes = 5,
            createdAt = "2026-12-06T07:42:05.000Z",
        )
        val prison = MockMovies.all[0].copy(
            id = "prison",
            name = "Trại Giam Hạnh Phúc",
            age = "T16",
            genre = "Gia đình, Hài, Tâm Lý",
            soon = false,
            ratingScore = 9.6,
            ratingCount = 8751,
            verifiedRatingCount = 8742,
            ratingSource = "MoMo Cinema",
            ratingTags = listOf("Đáng xem", "Hài hước"),
            reviews = listOf(prisonReview),
            reviewCount = 3,
        )
        val horrorReview = MovieReview(
            id = "momo-202",
            author = "Vũ Tuấn Anh",
            score = 9.0,
            content = "Diễn xuất Minh Hằng rất đỉnh, không khí rùng rợn.",
            tags = listOf("Hài lòng"),
            verifiedBuyer = true,
            createdAt = "2026-12-06T08:00:00.000Z",
        )
        val meMin = MockMovies.all[1].copy(
            id = "me-min",
            name = "Mẹ Mìn: Giao Kèo Với Quỷ",
            age = "T18",
            genre = "Kinh Dị, Bí ẩn",
            soon = false,
            ratingScore = 8.8,
            ratingCount = 1444,
            verifiedRatingCount = 1400,
            ratingSource = "MoMo Cinema",
            ratingTags = listOf("Hài lòng", "Tuyệt vời"),
            reviews = listOf(horrorReview),
            reviewCount = 2,
        )
        return DiscoverCatalog(
            businessDate = "2026-12-06",
            serverTime = "2026-12-06T11:00:00.000Z",
            sourceName = "MoMo Cinema",
            syncedAt = "2026-12-06T10:30:00.000Z",
            totalMovies = 2,
            genres = listOf(
                DiscoverGenreGroup(
                    key = "hai",
                    label = "Hài",
                    movieCount = 1,
                    ratedCount = 1,
                    movies = listOf(
                        DiscoverMovieItem(
                            movie = prison,
                            genres = listOf("Hài", "Tâm lý"),
                            availability = "NOW_SHOWING",
                            upcomingShowtimeCount = 16,
                            recommendationScore = 9.94,
                            recommendationBadge = "Cực phẩm · Đáng xem",
                            featuredReviews = listOf(prisonReview),
                            totalReviews = 3,
                        ),
                    ),
                ),
                DiscoverGenreGroup(
                    key = "kinh-di",
                    label = "Kinh dị",
                    movieCount = 1,
                    ratedCount = 1,
                    movies = listOf(
                        DiscoverMovieItem(
                            movie = meMin,
                            genres = listOf("Kinh dị"),
                            availability = "NOW_SHOWING",
                            upcomingShowtimeCount = 32,
                            recommendationScore = 9.13,
                            recommendationBadge = "Khán giả yêu thích",
                            featuredReviews = listOf(horrorReview),
                            totalReviews = 2,
                        ),
                    ),
                ),
            ),
        )
    }

    private class DiscoverFakeCatalog(
        var payload: DiscoverCatalog?,
        var failDiscover: Boolean = false,
        var gate: CompletableDeferred<Unit>? = null,
    ) : CatalogRepository {
        var discoverCalls = 0
        override suspend fun dates() = listOf("2026-12-06")
        override suspend fun movies(date: String) = CatalogDay(emptyList(), emptyList(), "2026-12-06T11:00:00.000Z")
        override suspend fun comingSoon() = emptyList<Movie>()
        override suspend fun discover(): DiscoverCatalog? {
            discoverCalls++
            gate?.let { withContext(NonCancellable) { it.await() } }
            if (failDiscover) error("Network error")
            return payload
        }
        override suspend fun movie(id: String) = payload!!.genres.flatMap { it.movies }.first { it.movie.id == id }.movie
        override suspend fun showtime(id: String) = MockCatalogRepository.showtime(id)
        override suspend fun showtimes(id: String, date: String) = ShowtimesResponse(date, emptyList(), "2026-12-06T11:00:00.000Z")
    }

    @Test fun discoverLoadsGenresFiltersByChipAndQueryAndClearsOnLogout() = runTest(dispatcher) {
        val catalog = DiscoverFakeCatalog(sampleDiscover())
        val vm = CineplexViewModel(MockAccountAdapter(MockAccountRepository()), catalog, { "2026-12-06" }, { 0L })
        vm.update(AuthForm(email = "user@cineplex.test", password = "123456"))
        vm.submit()
        advanceUntilIdle()

        vm.openDiscover()
        advanceUntilIdle()
        assertEquals(1, catalog.discoverCalls)
        assertEquals(listOf("Tất cả", "Hài", "Kinh dị"), vm.discoverGenres)
        assertEquals(2, vm.filteredDiscoverSections.size)
        assertEquals("Cực phẩm · Đáng xem", vm.filteredDiscoverSections[0].movies[0].recommendationBadge)

        vm.selectGenre("Kinh dị")
        assertEquals(1, vm.filteredDiscoverSections.size)
        assertEquals("me-min", vm.filteredDiscoverSections.single().movies.single().movie.id)

        vm.selectGenre("Tất cả")
        vm.query = "trai giam"
        assertEquals(1, vm.filteredDiscoverSections.size)
        assertEquals("prison", vm.filteredDiscoverSections.single().movies.single().movie.id)

        vm.logout()
        advanceUntilIdle()
        assertNull(vm.discoverCatalog)
        assertFalse(vm.discoverLoading)
    }

    @Test fun discoverFailureRecoversOnRetryAndLateResponseAfterLogoutIsIgnored() = runTest(dispatcher) {
        val catalog = DiscoverFakeCatalog(sampleDiscover(), failDiscover = true)
        val vm = CineplexViewModel(MockAccountAdapter(MockAccountRepository()), catalog, { "2026-12-06" }, { 0L })
        vm.update(AuthForm(email = "user@cineplex.test", password = "123456"))
        vm.submit()
        advanceUntilIdle()

        vm.openDiscover()
        advanceUntilIdle()
        assertTrue(vm.discoverError.isNotBlank())
        assertNull(vm.discoverCatalog)

        catalog.failDiscover = false
        vm.refreshDiscover()
        advanceUntilIdle()
        assertEquals("", vm.discoverError)
        assertNotNull(vm.discoverCatalog)

        val gate = CompletableDeferred<Unit>()
        catalog.gate = gate
        vm.refreshDiscover()
        runCurrent()
        assertTrue(vm.discoverLoading)
        vm.logout()
        gate.complete(Unit)
        advanceUntilIdle()
        assertNull(vm.discoverCatalog)
        assertFalse(vm.discoverLoading)
    }

    @Test fun discoverJsonContractAndDetailScheduleRatingFormatting() {
        val json = Json { ignoreUnknownKeys = true }
        val raw = """
            {
              "businessDate": "2026-12-06",
              "serverTime": "2026-12-06T11:00:00.000Z",
              "source": { "name": "MoMo Cinema", "syncedAt": "2026-12-06T10:30:00.000Z" },
              "totalMovies": 1,
              "genres": [
                {
                  "key": "hai",
                  "label": "Hài",
                  "movieCount": 1,
                  "ratedCount": 1,
                  "movies": [
                    {
                      "id": "m1",
                      "title": "Trại Giam Hạnh Phúc",
                      "durationMinutes": 123,
                      "ageRating": "T16",
                      "genre": "Hài",
                      "genres": ["Hài"],
                      "sourceUrl": "https://www.cgv.vn/default/m1.html",
                      "availability": "NOW_SHOWING",
                      "upcomingShowtimeCount": 12,
                      "ratingScore": 9.6,
                      "ratingCount": 8751,
                      "verifiedRatingCount": 8742,
                      "ratingSource": "MoMo Cinema",
                      "ratingTags": ["Đáng xem", "Hài hước"],
                      "recommendationScore": 9.94,
                      "recommendationBadge": "Cực phẩm · Đáng xem",
                      "featuredReviews": [
                        {
                          "id": "momo-1",
                          "author": "An",
                          "score": 10,
                          "content": "Rất đáng xem!",
                          "tags": ["Đáng xem"],
                          "verifiedBuyer": true,
                          "likes": 2,
                          "createdAt": "2026-12-06T07:42:05.000Z",
                          "source": "MOMO"
                        }
                      ],
                      "totalReviews": 1,
                      "editorialReview": {
                        "title": "Review phim",
                        "summary": "Hài nhân văn.",
                        "source": "MOMO"
                      }
                    }
                  ]
                }
              ]
            }
        """.trimIndent()
        val parsed = json.decodeFromString<DiscoverResponse>(raw).toCatalog()
        assertEquals("MoMo Cinema", parsed.sourceName)
        assertEquals(1, parsed.genres.size)
        val item = parsed.genres.single().movies.single()
        assertEquals(9.6, item.movie.ratingScore ?: 0.0, 0.001)
        assertEquals("Hài nhân văn.", item.movie.editorialReview?.summary)

        val meta = DetailSchedule.filmMeta(item.movie)
        assertEquals("9.6/10", meta.rating)
        assertEquals("8,8K đánh giá · 8,7K đã mua vé", meta.reviewCount)
        assertEquals("MoMo Cinema", meta.ratingSource)

        assertEquals("10", formatRatingScore(10.0))
        assertEquals("8.8", formatRatingScore(8.8))
        assertEquals("88", formatRatingCount(88))
        assertEquals("1,4K", formatRatingCount(1444))
    }

    @Test fun switchingToDiscoverOrHomeFromVoucherTicketsAndProfileAlwaysWorks() = runTest(dispatcher) {
        val catalog = DiscoverFakeCatalog(sampleDiscover())
        val vm = CineplexViewModel(MockAccountAdapter(MockAccountRepository()), catalog, { "2026-12-06" }, { 0L })
        vm.update(AuthForm(email = "user@cineplex.test", password = "123456"))
        vm.submit()
        advanceUntilIdle()

        // Voucher -> Khám phá
        vm.vouchers()
        assertEquals(Screen.VOUCHERS, vm.screen)
        vm.openDiscover()
        advanceUntilIdle()
        assertEquals(Screen.HOME, vm.screen)
        assertTrue(vm.discover)
        assertNull(vm.notice)
        assertNotNull(vm.discoverCatalog)

        // Khám phá -> Vé của tôi -> Trang chủ (must reset discover = false)
        vm.tickets()
        assertEquals(Screen.TICKETS, vm.screen)
        vm.openHome()
        assertEquals(Screen.HOME, vm.screen)
        assertFalse(vm.discover)
        assertNull(vm.notice)

        // Vé của tôi -> Khám phá
        vm.tickets()
        assertEquals(Screen.TICKETS, vm.screen)
        vm.openDiscover()
        advanceUntilIdle()
        assertEquals(Screen.HOME, vm.screen)
        assertTrue(vm.discover)
        assertNull(vm.notice)

        // Khám phá -> Tài khoản -> Khám phá & Tài khoản -> Trang chủ
        vm.account()
        assertEquals(Screen.PROFILE, vm.screen)
        vm.openDiscover()
        advanceUntilIdle()
        assertEquals(Screen.HOME, vm.screen)
        assertTrue(vm.discover)
        assertNull(vm.notice)

        vm.account()
        assertEquals(Screen.PROFILE, vm.screen)
        vm.customerHome()
        assertEquals(Screen.HOME, vm.screen)
        assertFalse(vm.discover)
    }

    @Test fun discoverExcludesComingSoonAndArchiveMovies() = runTest(dispatcher) {
        val base = sampleDiscover()
        val soonMovie = MockMovies.all[2].copy(id = "soon-1", name = "Phim Sắp Chiếu", genre = "Hoạt hình", soon = true)
        val archiveMovie = MockMovies.all[3].copy(id = "arch-1", name = "Phim Đã Chiếu", genre = "Tài liệu", soon = false)
        val mixed = base.copy(
            genres = base.genres + listOf(
                DiscoverGenreGroup(
                    key = "hoat-hinh",
                    label = "Hoạt hình",
                    movieCount = 1,
                    ratedCount = 0,
                    movies = listOf(
                        DiscoverMovieItem(
                            movie = soonMovie,
                            genres = listOf("Hoạt hình"),
                            availability = "COMING_SOON",
                            upcomingShowtimeCount = 0,
                        ),
                    ),
                ),
                DiscoverGenreGroup(
                    key = "tai-lieu",
                    label = "Tài liệu",
                    movieCount = 1,
                    ratedCount = 1,
                    movies = listOf(
                        DiscoverMovieItem(
                            movie = archiveMovie,
                            genres = listOf("Tài liệu"),
                            availability = "ARCHIVE",
                            upcomingShowtimeCount = 0,
                        ),
                    ),
                ),
            ),
        )
        val catalog = DiscoverFakeCatalog(mixed)
        val vm = CineplexViewModel(MockAccountAdapter(MockAccountRepository()), catalog, { "2026-12-06" }, { 0L })
        vm.update(AuthForm(email = "user@cineplex.test", password = "123456"))
        vm.submit()
        advanceUntilIdle()

        vm.openDiscover()
        advanceUntilIdle()
        assertEquals(listOf("Tất cả", "Hài", "Kinh dị"), vm.discoverGenres)
        assertEquals(2, vm.filteredDiscoverSections.size)
        assertTrue(vm.filteredDiscoverSections.flatMap { it.movies }.all { it.availability == "NOW_SHOWING" })
        assertFalse(vm.genreFilteredMovies.any { it.id == "soon-1" || it.id == "arch-1" })
    }
}
