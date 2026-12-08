package com.nhom8.cineplex.ui

import androidx.compose.runtime.*
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nhom8.cineplex.data.*
import com.nhom8.cineplex.model.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class CineplexViewModel(private val repository: AccountRepository? = null, private val catalog: CatalogRepository? = null, private val today: () -> String = { vietnamDate() }, private val monotonicMillis: () -> Long = { System.nanoTime() / 1_000_000 }) : ViewModel() {
    constructor(mock: MockAccountRepository) : this(MockAccountAdapter(mock), MockCatalogRepository)
    var screen by mutableStateOf(Screen.LOGIN); private set
    var form by mutableStateOf(AuthForm()); private set
    var errors by mutableStateOf<Map<String, String>>(emptyMap()); private set
    var feedback by mutableStateOf(""); private set
    var success by mutableStateOf(false); private set
    var staffRequired by mutableStateOf(false); private set
    var loading by mutableStateOf(false); private set
    var session by mutableStateOf<Session?>(null); private set
    var verificationEmail by mutableStateOf(""); private set
    var query by mutableStateOf("")
    var soon by mutableStateOf(false)
    var discover by mutableStateOf(false)
    var selectedGenre by mutableStateOf("Tất cả")
    var discoverCatalog by mutableStateOf<DiscoverCatalog?>(null); private set
    var discoverLoading by mutableStateOf(false); private set
    var discoverError by mutableStateOf(""); private set
    var recommendations by mutableStateOf<PersonalizedRecommendations?>(null); private set
    val discoverMovies get() = movies.filter { it.soon.not() && slotsFor(it.id, filtered = false).isNotEmpty() }.distinctBy { it.id }
    val discoverGenres: List<String>
        get() {
            val remote = discoverCatalog
            return if (remote != null) {
                listOf("Tất cả") + remote.genres
                    .filter { group -> group.movies.any { it.availability == "NOW_SHOWING" } }
                    .map { it.label }
            } else {
                listOf("Tất cả") + discoverMovies.flatMap { it.genre.split(Regex("[,·|/]")) }.map { it.trim() }.filter { it.isNotEmpty() }.distinct().sorted()
            }
        }
    val filteredDiscoverSections: List<DiscoverGenreGroup>
        get() {
            val remote = discoverCatalog
            val sections = if (remote != null) {
                remote.genres
            } else {
                val grouped = linkedMapOf<String, MutableList<DiscoverMovieItem>>()
                discoverMovies.forEach { item ->
                    val labels = item.genre.split(Regex("[,·|/]")).map { it.trim() }.filter { it.isNotEmpty() }.distinct().ifEmpty { listOf("Khác") }
                    val wrapped = DiscoverMovieItem(
                        movie = item,
                        genres = labels,
                        availability = "NOW_SHOWING",
                        upcomingShowtimeCount = slotsFor(item.id, filtered = false).size,
                        recommendationScore = item.ratingScore ?: 0.0,
                        recommendationBadge = "Đang chiếu tại rạp",
                        featuredReviews = item.reviews.take(3),
                        totalReviews = maxOf(item.reviewCount, item.reviews.size),
                    )
                    labels.forEach { label -> grouped.getOrPut(label) { mutableListOf() }.add(wrapped) }
                }
                grouped.entries.sortedBy { it.key }.map { (label, list) ->
                    DiscoverGenreGroup(
                        key = label.lowercase(),
                        label = label,
                        movieCount = list.size,
                        ratedCount = list.count { it.movie.ratingScore != null && it.movie.ratingCount > 0 },
                        movies = list,
                    )
                }
            }
            return sections
                .filter { selectedGenre == "Tất cả" || it.label.equals(selectedGenre, ignoreCase = true) }
                .mapNotNull { section ->
                    val matched = section.movies.filter { it.availability == "NOW_SHOWING" && matchesMovieQuery(it.movie, query) }
                    if (matched.isEmpty()) null else section.copy(
                        movies = matched,
                        movieCount = matched.size,
                        ratedCount = matched.count { it.movie.ratingScore != null && it.movie.ratingCount > 0 },
                    )
                }
        }
    val genreFilteredMovies: List<Movie>
        get() {
            val remote = discoverCatalog
            return if (remote != null) {
                filteredDiscoverSections.flatMap { section -> section.movies.map { it.movie } }.distinctBy { it.id }
            } else {
                discoverMovies.filter { selectedGenre == "Tất cả" || it.genre.split(Regex("[,·|/]")).any { genre -> genre.trim().equals(selectedGenre, true) } }.let { searchMovies(it, query) }
            }
        }
    var movie by mutableStateOf<Movie?>(null); private set
    var selectedShowtime by mutableStateOf<ShowtimeDto?>(null); private set
    var scheduleChecking by mutableStateOf(false); private set
    var seatReturnScreen by mutableStateOf(Screen.SHOWTIMES); private set
    private var selectionRequest: Job? = null
    private var selectionEpoch = 0
    val scheduleSlots get() = upcomingSlots(showtimes, nowMillis)
    private fun canContinue(slot: ShowtimeDto) = slot.movieId == movie?.id && slot.status == "ACTIVE" &&
        vietnamDate(java.util.Date(isoMillis(slot.startAt))) == catalogDate && isoMillis(slot.startAt) > nowMillis && slot.totalSeats > 0 && slot.availableSeats > 0
    private fun cancelShowtimeCheck() { selectionEpoch++; selectionRequest?.cancel(); selectionRequest = null; scheduleChecking = false }
    private fun clearScheduleSelection() {
        selectedShowtime = null
        if (screen == Screen.SEAT_SUMMARY || screen == Screen.SEAT_HANDOFF) {
            screen = seatReturnScreen
            if (screen == Screen.HOME) movie = null
        }
    }
    var signupCccd by mutableStateOf<CccdPayload?>(null); private set
    var deferSignupCccd by mutableStateOf(false); private set
    var signupCccdError by mutableStateOf(""); private set
    var cccdVerifySheet by mutableStateOf(false); private set
    var cccdVerifying by mutableStateOf(false); private set
    var cccdVerifyError by mutableStateOf(""); private set
    private var cccdEpoch = 0
    private var lastAgeVietnamDate = ""
    val currentVietnamDate: String
        get() = if (nowMillis > 0L) vietnamDate(java.util.Date(nowMillis)) else today()
    val currentCustomerAge: Int?
        get() {
            val current = session ?: return null
            if (current.role != Role.CUSTOMER || current.needsCccdVerification) return null
            return current.birthDate?.let { CitizenIdAge.ageOnDate(it, currentVietnamDate) } ?: current.age
        }
    fun movieBookingAccess(target: Movie): MovieBookingAccess {
        val current = session ?: return MovieBookingAccess.Allowed
        if (current.role != Role.CUSTOMER) return MovieBookingAccess.Allowed
        if (!DetailSchedule.requiresCccd(target)) return MovieBookingAccess.Allowed
        if (current.needsCccdVerification) return MovieBookingAccess.NeedsCccd
        val limit = DetailSchedule.ageLimit(target) ?: return MovieBookingAccess.Allowed
        val age = currentCustomerAge
        return if (age == null || age < limit) MovieBookingAccess.UnderAge(limit, age) else MovieBookingAccess.Allowed
    }
    private fun ensureMovieAccess(target: Movie): Boolean = when (val access = movieBookingAccess(target)) {
        MovieBookingAccess.Allowed -> true
        MovieBookingAccess.NeedsCccd -> {
            openCccdVerifySheet()
            false
        }
        is MovieBookingAccess.UnderAge -> {
            notice = Notice(
                "Chưa đủ tuổi đặt vé",
                "Phim phân loại T${access.requiredAge} dành cho khán giả từ đủ ${access.requiredAge} tuổi. Độ tuổi hiện tại của bạn theo CCCD là ${access.currentAge ?: "chưa xác định"} tuổi."
            )
            false
        }
    }
    fun onSignupCccdScanned(payload: CccdPayload) {
        signupCccd = payload; deferSignupCccd = false; signupCccdError = ""; errors = errors - "cccd"
    }
    fun onSignupCccdFailed(message: String) { signupCccdError = message }
    fun toggleDeferSignupCccd(defer: Boolean) {
        deferSignupCccd = defer
        if (defer) { signupCccd = null; signupCccdError = ""; errors = errors - "cccd" }
    }
    fun clearSignupCccd() { signupCccd = null; signupCccdError = "" }
    fun openCccdVerifySheet() {
        if (session?.needsCccdVerification == true) { cccdVerifyError = ""; cccdVerifySheet = true }
    }
    fun closeCccdVerifySheet() {
        if (!cccdVerifying) { cccdVerifySheet = false; cccdVerifyError = "" }
    }
    fun onAccountCccdFailed(message: String) {
        cccdVerifyError = message
        if (!cccdVerifySheet) notice = Notice("Chưa quét được CCCD", message)
    }
    fun submitAccountCccd(payload: CccdPayload) {
        val current = session ?: return
        if (cccdVerifying || current.role != Role.CUSTOMER) return
        val epoch = ++cccdEpoch
        cccdVerifying = true
        cccdVerifyError = ""
        viewModelScope.launch {
            try {
                val updated = repo.verifyCccd(payload)
                if (epoch != cccdEpoch) return@launch
                updated.serverTime?.let(::recordClock)
                session = updated
                cccdVerifySheet = false
                cccdVerifyError = ""
                refreshRecommendations(force = true)
                val ageText = currentCustomerAge?.let { "$it tuổi" } ?: ""
                notice = Notice(
                    "Xác thực độ tuổi thành công",
                    if (ageText.isNotEmpty()) "Tài khoản đã xác thực CCCD ($ageText). Các bộ phim phù hợp độ tuổi đã được mở khóa." else "Tài khoản đã xác thực CCCD thành công."
                )
            } catch (e: CancellationException) { throw e }
            catch (e: ApiFailure) {
                if (epoch == cccdEpoch) {
                    cccdVerifyError = e.message
                    if (!cccdVerifySheet) notice = Notice("Xác thực CCCD thất bại", e.message)
                }
            } catch (_: Exception) {
                if (epoch == cccdEpoch) {
                    cccdVerifyError = "Không thể gửi dữ liệu CCCD tới máy chủ. Kiểm tra mạng và thử lại."
                    if (!cccdVerifySheet) notice = Notice("Lỗi xác thực CCCD", cccdVerifyError)
                }
            } finally {
                if (epoch == cccdEpoch) cccdVerifying = false
            }
        }
    }
    fun openSchedule() {
        val selected = movie ?: return
        if (session?.role == Role.CUSTOMER && ensureMovieAccess(selected)) { screen = Screen.SHOWTIMES; refreshMovie() }
    }
    fun openDiscover() {
        if (session?.role == Role.CUSTOMER) {
            val fromOtherScreen = screen != Screen.HOME
            notice = null
            discover = true
            soon = false
            selectedGenre = "Tất cả"
            screen = Screen.HOME
            loadDiscover()
            refreshRecommendations(force = fromOtherScreen)
        }
    }
    fun openHome() {
        if (session?.role == Role.CUSTOMER) {
            val fromOtherScreen = screen != Screen.HOME
            notice = null
            discover = false
            selectedGenre = "Tất cả"
            screen = Screen.HOME
            refreshRecommendations(force = fromOtherScreen)
        }
    }
    fun selectGenre(genre: String) {
        if (genre == "Tất cả" || discoverGenres.any { it.equals(genre, ignoreCase = true) }) {
            selectedGenre = discoverGenres.firstOrNull { it.equals(genre, ignoreCase = true) } ?: genre
        }
    }
    fun refreshDiscover() { if (session?.role == Role.CUSTOMER && catalog != null) loadDiscover() }
    fun chooseShowtime(id: String) { if (!detailLoading && detailError.isEmpty() && !scheduleChecking) { clearScheduleSelection(); selectedShowtime = scheduleSlots.firstOrNull { it.id == id && canContinue(it) } } }
    fun continueSchedule() {
        tickCatalogClock()
        val selectedMovie = movie ?: return
        if (detailLoading || detailError.isNotEmpty() || scheduleChecking || selectedShowtime?.let { selected -> scheduleSlots.any { it.id == selected.id && canContinue(it) } } != true) return
        if (ensureMovieAccess(selectedMovie)) checkSelectedShowtime()
    }
    private fun checkSelectedShowtime() {
        val selected = selectedShowtime ?: return
        val api = catalog ?: return
        val origin = screen
        if (origin != Screen.HOME && origin != Screen.SHOWTIMES) return
        tickCatalogClock()
        if (selectedShowtime?.id != selected.id || !canContinue(selected) || scheduleChecking) return
        val date = catalogDate
        val epoch = ++selectionEpoch
        scheduleChecking = true
        selectionRequest = viewModelScope.launch {
            try {
                val response = api.showtime(selected.id)
                if (epoch != selectionEpoch || session?.role != Role.CUSTOMER || screen != origin || catalogDate != date || selectedShowtime?.id != selected.id) return@launch
                recordClock(response.serverTime)
                if (canContinue(response.item)) {
                    selectedShowtime = response.item; seatReturnScreen = origin; screen = Screen.SEAT_SUMMARY
                } else {
                    clearScheduleSelection(); if (origin == Screen.HOME) { movie = null; refreshCatalog() } else refreshMovie()
                    notice = Notice("Suất chiếu không còn khả dụng", "Suất đã bắt đầu, bị hủy hoặc không còn ghế. Hãy chọn suất khác.")
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                if (epoch == selectionEpoch) {
                    clearScheduleSelection(); if (origin == Screen.HOME) { movie = null; refreshCatalog() } else refreshMovie()
                    notice = Notice("Chưa thể xác nhận suất chiếu", "Không tải được thông tin mới nhất. Kiểm tra mạng và chọn lại suất.")
                }
            } finally { if (epoch == selectionEpoch) { scheduleChecking = false; selectionRequest = null } }
        }
    }
    fun chooseAnotherMovie() { clearScheduleSelection(); detailEpoch++; detailRequest?.cancel(); movie = null; screen = Screen.HOME }
    var notice by mutableStateOf<Notice?>(null); private set
    var dialog by mutableStateOf<String?>(null); private set
    var googleRequested by mutableStateOf(false); private set
    var movies by mutableStateOf<List<Movie>>(emptyList()); private set
    var showtimes by mutableStateOf<List<ShowtimeDto>>(emptyList()); private set
    var catalogShowtimes by mutableStateOf<List<ShowtimeDto>>(emptyList()); private set
    var nowMillis by mutableStateOf(0L); private set
    var timeWindow by mutableStateOf(0); private set
    var trailer by mutableStateOf<Movie?>(null); private set
    private var serverMillis = 0L
    private var clockRecordedAt = 0L
    fun tickCatalogClock() {
        nowMillis = if (serverMillis == 0L) System.currentTimeMillis() else serverMillis + (monotonicMillis() - clockRecordedAt).coerceAtLeast(0)
        val vnDate = currentVietnamDate
        if (lastAgeVietnamDate.isNotEmpty() && lastAgeVietnamDate != vnDate && session?.role == Role.CUSTOMER) {
            lastAgeVietnamDate = vnDate
            refreshProfile()
        } else if (lastAgeVietnamDate.isEmpty()) {
            lastAgeVietnamDate = vnDate
        }
        if (screen !in listOf(Screen.SEAT_SUMMARY, Screen.SEAT_HANDOFF) && !scheduleChecking && selectedShowtime?.let { !canContinue(it) } == true) { clearScheduleSelection() }
    }
    private fun recordClock(value: String) { serverMillis = isoMillis(value); clockRecordedAt = monotonicMillis(); tickCatalogClock() }
    fun selectTimeWindow(value: Int) { require(value in timeWindows.indices); timeWindow = value }
    fun slotsFor(id: String, filtered: Boolean = true) = upcomingSlots(catalogShowtimes.filter { it.movieId == id }, nowMillis, if (filtered) timeWindow else 0)
    val visibleShowtimes get() = upcomingSlots(showtimes, nowMillis, timeWindow)
    fun openTrailer(value: Movie) { val id = DetailSchedule.filmMeta(value).trailerYoutubeId; if (session?.role == Role.CUSTOMER && id?.matches(Regex("[A-Za-z0-9_-]{11}")) == true) trailer = value.copy(trailerYoutubeId = id) }
    fun closeTrailer() { trailer = null }
    fun showSlot(slot: ShowtimeDto) {
        tickCatalogClock()
        if (session?.role != Role.CUSTOMER || screen != Screen.HOME || scheduleChecking) return
        val selectedMovie = movies.firstOrNull { it.id == slot.movieId } ?: return
        if (slot.status != "ACTIVE" || isoMillis(slot.startAt) <= nowMillis || slot.totalSeats <= 0 || slot.availableSeats <= 0) {
            notice = Notice("Suất chiếu không còn khả dụng", "Suất đã bắt đầu hoặc không còn ghế. Hãy chọn suất khác.")
            return
        }
        if (!ensureMovieAccess(selectedMovie)) return
        clearScheduleSelection()
        movie = selectedMovie
        selectedShowtime = slot
        checkSelectedShowtime()
    }
    var catalogDate by mutableStateOf(""); private set
    var availableDates by mutableStateOf<List<String>>(emptyList()); private set
    val todayDate get() = today()
    val catalogDateChoices: List<String> get() {
        val first = today()
        val end = nextCalendarDate(maxOf(availableDates.maxOrNull() ?: first, first))
        return (generateSequence(first, ::nextCalendarDate).takeWhile { it <= end }.toList() + catalogDate.ifBlank { first }).filter { it >= first }.distinct().sorted()
    }
    private var lastCatalogToday = ""
    var catalogLoading by mutableStateOf(false); private set
    var catalogError by mutableStateOf(""); private set
    var comingSoonMovies by mutableStateOf<List<Movie>>(emptyList()); private set
    var soonLoading by mutableStateOf(false); private set
    var soonError by mutableStateOf(""); private set
    var detailLoading by mutableStateOf(false); private set
    var detailError by mutableStateOf(""); private set
    val fixtureCatalog get() = catalog === MockCatalogRepository
    val filteredMovies get() = if (soon) searchMovies(comingSoonMovies, query) else searchMovies(movies.filter { it.soon == soon && slotsFor(it.id).isNotEmpty() }, query)
    private var catalogRequest: Job? = null
    private var soonRequest: Job? = null
    private var detailRequest: Job? = null
    private var discoverRequest: Job? = null
    private var recommendationsRequest: Job? = null
    private var catalogEpoch = 0
    private var soonEpoch = 0
    private var detailEpoch = 0
    private var discoverEpoch = 0
    private var recommendationsEpoch = 0
    private fun clearCatalog() {
        catalogEpoch++; soonEpoch++; detailEpoch++; discoverEpoch++; recommendationsEpoch++
        catalogRequest?.cancel(); soonRequest?.cancel(); detailRequest?.cancel(); discoverRequest?.cancel(); recommendationsRequest?.cancel()
        catalogRequest = null; soonRequest = null; detailRequest = null; discoverRequest = null; recommendationsRequest = null; movies = emptyList(); showtimes = emptyList(); catalogShowtimes = emptyList(); movie = null; trailer = null; clearScheduleSelection(); timeWindow = 0; serverMillis = 0L; nowMillis = 0L
        catalogLoading = false; soonLoading = false; detailLoading = false; discoverLoading = false; catalogError = ""; soonError = ""; detailError = ""; discoverError = ""; discoverCatalog = null; recommendations = null; catalogDate = ""; availableDates = emptyList(); lastCatalogToday = ""; lastAgeVietnamDate = ""; comingSoonMovies = emptyList()
    }
    fun selectCatalogDate(date: String) {
        calendarDateMillis(date)
        if (date < today() || session?.role != Role.CUSTOMER || catalog == null) return
        soon = false
        if (date == catalogDate) return
        clearScheduleSelection()
        catalogRequest?.cancel(); catalogRequest = null; catalogDate = date
        refreshCatalog()
    }
    fun refreshCatalog(force: Boolean = true) {
        if (session?.role != Role.CUSTOMER || catalog == null) return
        val currentToday = today()
        val date = maxOf(catalogDate.ifBlank { currentToday }, currentToday)
        if (!force && catalogDate == date && lastCatalogToday == currentToday) return
        if (catalogRequest?.isActive == true && catalogDate == date) return
        if (catalogDate != date) clearScheduleSelection()
        loadComingSoon()
        val epoch = ++catalogEpoch; catalogRequest?.cancel(); catalogDate = date; lastCatalogToday = currentToday; catalogLoading = true; catalogError = ""; movies = emptyList(); catalogShowtimes = emptyList()
        catalogRequest = viewModelScope.launch {
            try { val dates = catalog.dates(); val result = catalog.movies(date); if (epoch == catalogEpoch) { availableDates = dates; movies = result.movies; catalogShowtimes = result.showtimes; recordClock(result.serverTime) } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (epoch == catalogEpoch) catalogError = "Không tải được danh sách phim. Kiểm tra mạng rồi thử lại." }
            finally { if (epoch == catalogEpoch) catalogLoading = false }
        }
        if (screen in listOf(Screen.DETAIL, Screen.SHOWTIMES)) refreshMovie()
    }
    fun refreshComingSoon() { if (session?.role == Role.CUSTOMER && catalog != null) loadComingSoon() }
    private fun loadComingSoon() {
        val api = catalog ?: return
        val epoch = ++soonEpoch; soonRequest?.cancel(); soonLoading = true; soonError = ""
        soonRequest = viewModelScope.launch {
            try {
                val films = api.comingSoon()
                if (epoch == soonEpoch) comingSoonMovies = films
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (epoch == soonEpoch) { comingSoonMovies = emptyList(); soonError = "Không tải được danh sách phim sắp chiếu. Kiểm tra mạng rồi thử lại." } }
            finally { if (epoch == soonEpoch) { soonLoading = false; soonRequest = null } }
        }
    }
    private fun loadDiscover() {
        val api = catalog ?: return
        val epoch = ++discoverEpoch; discoverRequest?.cancel(); discoverLoading = true; discoverError = ""
        discoverRequest = viewModelScope.launch {
            try {
                val result = api.discover()
                if (epoch == discoverEpoch) {
                    discoverCatalog = result
                    result?.serverTime?.let(::recordClock)
                    if (selectedGenre != "Tất cả") {
                        val matched = discoverGenres.firstOrNull { it.equals(selectedGenre, ignoreCase = true) }
                        selectedGenre = matched ?: "Tất cả"
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                if (epoch == discoverEpoch) {
                    discoverError = "Không tải được gợi ý & đánh giá phim. Kiểm tra mạng rồi thử lại."
                }
            } finally {
                if (epoch == discoverEpoch) { discoverLoading = false; discoverRequest = null }
            }
        }
    }
    fun refreshRecommendations(force: Boolean = true) {
        val api = catalog ?: return
        if (session?.role != Role.CUSTOMER) return
        if (!force && recommendations != null) return
        if (!force && recommendationsRequest?.isActive == true) return
        val epoch = ++recommendationsEpoch
        recommendationsRequest?.cancel()
        recommendationsRequest = viewModelScope.launch {
            try {
                val result = api.recommendations()
                if (epoch == recommendationsEpoch) {
                    recommendations = result
                    result?.serverTime?.let(::recordClock)
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* Keep home and discover clean if recommendation endpoint fails */ }
            finally {
                if (epoch == recommendationsEpoch) { recommendationsRequest = null }
            }
        }
    }
    fun refreshMovie() {
        val selected = movie ?: return
        if (session?.role != Role.CUSTOMER || catalog == null) return
        val epoch = ++detailEpoch; detailRequest?.cancel(); detailLoading = true; detailError = ""; showtimes = emptyList()
        val date = catalogDate.ifBlank { today() }
        detailRequest = viewModelScope.launch {
            try {
                val updated = catalog.movie(selected.id); val slots = catalog.showtimes(selected.id, date)
                if (epoch == detailEpoch) {
                    movie = updated; showtimes = slots.items; recordClock(slots.serverTime)
                    selectedShowtime?.let { old ->
                        val fresh = showtimes.firstOrNull { it.id == old.id && canContinue(it) }
                        if (fresh == null) { clearScheduleSelection() } else selectedShowtime = fresh
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (epoch == detailEpoch) { clearScheduleSelection(); detailError = "Không tải được chi tiết/lịch chiếu. Hãy thử lại." } }
            finally { if (epoch == detailEpoch) detailLoading = false }
        }
    }
    private var pendingGoogleEmail: String? = null
    private var request: Job? = null
    private var version = 0
    private val repo get() = repository ?: error("Account repository not initialized")
    init { if (repository != null && repository !is MockAccountAdapter) run { repository.restore()?.let(::signedIn) } }
    private fun home() = when (session?.role) { Role.ADMIN -> Screen.ADMIN; Role.STAFF -> Screen.STAFF_HOME; else -> Screen.HOME }
    private fun awaitVerification(email: String, message: String = "Hãy xác thực email trước khi tiếp tục.") {
        clearCatalog(); session = null; form = AuthForm(); verificationEmail = repo.normalizeEmail(email)
        screen = Screen.VERIFY_EMAIL; feedback = message; success = false; notice = null; dialog = null
    }
    fun verificationLogin() { val email = verificationEmail; navigate(Screen.LOGIN); form = AuthForm(email = email) }
    private fun signedIn(value: Session) {
        if (value.role == Role.CUSTOMER && value.emailVerifiedAt == null) { awaitVerification(value.email); return }
        verificationEmail = ""; session = value; value.serverTime?.let(::recordClock); form = AuthForm(); errors = emptyMap()
        signupCccd = null; deferSignupCccd = false; signupCccdError = ""; cccdVerifySheet = false; cccdVerifyError = ""
        screen = home(); refreshCatalog(); refreshRecommendations(force = true)
    }
    private fun run(force: Boolean = false, block: suspend () -> Unit) {
        if (loading && !force) return
        val epoch = ++version; loading = true; feedback = ""; errors = emptyMap()
        request = viewModelScope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: ApiFailure) {
                if (epoch == version) {
                    if (e.code == "EMAIL_NOT_VERIFIED") { awaitVerification(e.email ?: session?.email ?: form.email, e.message); return@launch }
                    feedback = if (e.code == "HTTP_429") "Vui lòng chờ một phút rồi gửi lại." else e.message; success = false
                    errors = e.fields.mapKeys { if (it.key == "fullName") "name" else it.key }
                    staffRequired = e.code == "WRONG_PORTAL" && screen == Screen.LOGIN
                    if (session != null && e.code in listOf("SESSION_REVOKED", "ACCOUNT_UNAVAILABLE", "INVALID_TOKEN", "SESSION_CANCELED")) { session = null; clearCatalog(); screen = Screen.LOGIN; dialog = null }
                    if (screen !in listOf(Screen.LOGIN, Screen.SIGNUP, Screen.STAFF, Screen.VERIFY_EMAIL)) notice = Notice("Không thực hiện được", e.message)
                }
            } catch (_: Exception) { if (epoch == version) { feedback = "Không thực hiện được. Hãy thử lại."; if (session != null) notice = Notice("Lỗi", feedback) } }
            finally { if (epoch == version) loading = false }
        }
    }
    fun update(value: AuthForm) { if (!loading) form = value }
    fun validateField(key: String) {
        if (loading) return
        val found = repo.validate(form, screen == Screen.SIGNUP)
        errors = errors.toMutableMap().apply { remove(key); found[key]?.let { put(key, it) }; if (key == "password" && form.confirm.isNotEmpty()) { remove("confirm"); found["confirm"]?.let { put("confirm", it) } } }
    }
    fun navigate(target: Screen) {
        if (target !in listOf(Screen.LOGIN, Screen.SIGNUP, Screen.STAFF)) return
        clearCatalog(); version++; request?.cancel(); request = null; loading = false; googleRequested = false; pendingGoogleEmail = null
        verificationEmail = ""; session = null; screen = target; form = AuthForm(); errors = emptyMap(); feedback = ""; success = false; staffRequired = false; notice = null; dialog = null
        signupCccd = null; deferSignupCccd = false; signupCccdError = ""; cccdEpoch++; cccdVerifySheet = false; cccdVerifying = false; cccdVerifyError = ""
    }
    fun submit() {
        if (loading || screen !in listOf(Screen.LOGIN, Screen.SIGNUP, Screen.STAFF)) return
        val signup = screen == Screen.SIGNUP
        errors = repo.validate(form, signup); feedback = ""; success = false; staffRequired = false
        if (signup && signupCccd == null && !deferSignupCccd) {
            errors = errors + ("cccd" to "Hãy quét chip CCCD để xác thực độ tuổi, hoặc chọn Quét sau (chỉ đặt được phim P).")
        }
        if (errors.isNotEmpty()) return
        val submitted = form; val submittedCccd = if (signup) signupCccd else null; val staff = screen == Screen.STAFF
        run {
            if (signup) {
                val result = repo.register(submitted, submittedCccd)
                signupCccd = null; deferSignupCccd = false; signupCccdError = ""
                awaitVerification(result.email, result.message); success = result.emailSent
            }
            else when (val r = repo.login(submitted, staff)) {
                is LoginResult.Success -> signedIn(r.session)
                LoginResult.InvalidCredentials -> feedback = "Sai tài khoản hoặc mật khẩu. Vui lòng kiểm tra và thử lại."
                LoginResult.Forbidden -> feedback = "Tài khoản không có quyền truy cập"
                LoginResult.StaffRequired -> { feedback = "Đây là tài khoản quản trị viên. Vui lòng chuyển sang đăng nhập nhân viên."; staffRequired = true }
            }
        }
    }
    fun openMovie(value: Movie) { if (session?.role == Role.CUSTOMER) { movie = value; clearScheduleSelection(); screen = Screen.DETAIL; refreshMovie() } }
    fun seatHandoff() { if (screen == Screen.SEAT_SUMMARY && selectedShowtime != null) screen = Screen.SEAT_HANDOFF }
    fun resumeHold(showtimeId: String) {
        val api=catalog ?: return
        if(session?.role!=Role.CUSTOMER || screen!=Screen.HOME || scheduleChecking) return
        val epoch=++selectionEpoch; scheduleChecking=true
        selectionRequest=viewModelScope.launch {
            try {
                val slot=api.showtime(showtimeId).item; val film=api.movie(slot.movieId)
                if(epoch!=selectionEpoch || session?.role!=Role.CUSTOMER || screen!=Screen.HOME) return@launch
                if (!ensureMovieAccess(film)) return@launch
                movie=film; selectedShowtime=slot; seatReturnScreen=Screen.HOME; screen=Screen.SEAT_HANDOFF
            } catch(e: CancellationException) { throw e }
              catch(_: Exception) { if(epoch==selectionEpoch) notice=Notice("Chưa mở được giữ chỗ","Kiểm tra kết nối và thử lại.") }
            finally { if(epoch==selectionEpoch) {scheduleChecking=false;selectionRequest=null} }
        }
    }
    fun back() {
        if (cccdVerifySheet) { closeCccdVerifySheet(); return }
        if (trailer != null) { closeTrailer(); return }
        if (notice != null) { dismissNotice(); return }
        if (dialog != null) { if (!loading) dialog = null; return }
        when (screen) { Screen.VERIFY_EMAIL -> verificationLogin(); Screen.SIGNUP, Screen.STAFF -> navigate(Screen.LOGIN); Screen.VOUCHERS -> screen = voucherReturnScreen; Screen.TICKETS -> screen = Screen.HOME; Screen.SEAT_HANDOFF -> screen = Screen.SEAT_SUMMARY; Screen.SEAT_SUMMARY -> { screen = seatReturnScreen; if (screen == Screen.HOME) { selectedShowtime = null; movie = null } }; Screen.SHOWTIMES -> { cancelShowtimeCheck(); screen = Screen.DETAIL }; Screen.DETAIL -> { clearScheduleSelection(); detailEpoch++; detailRequest?.cancel(); detailLoading = false; movie = null; showtimes = emptyList(); screen = Screen.HOME }; Screen.PROFILE -> screen = home(); else -> Unit }
    }
    fun logout() {
        query = ""; soon = false; discover = false; selectedGenre = "Tất cả"; movie = null; navigate(Screen.LOGIN)
        if (repository !is MockAccountAdapter) run { repo.logout() }
    }
    fun dismissNotice() { notice = null }
    fun closeDialog() { if (!loading) { dialog = null; feedback = ""; errors = emptyMap() } }
    fun account() { if (session != null) { notice = null; screen = Screen.PROFILE; refreshProfile() } }
    fun tickets() { if (session?.role == Role.CUSTOMER) { notice = null; screen = Screen.TICKETS } }
    private var voucherReturnScreen=Screen.HOME
    fun customerHome() { openHome() }
    fun vouchers() { if (session?.role == Role.CUSTOMER && screen!=Screen.VOUCHERS) {voucherReturnScreen=if(screen==Screen.PROFILE)Screen.PROFILE else Screen.HOME;screen=Screen.VOUCHERS} }
    fun refreshProfile() {
        if (session == null || repository is MockAccountAdapter || loading || cccdVerifying) return
        run {
            val oldEmail = session?.email
            val current = repo.me()
            if (oldEmail != null && current.email != oldEmail) {
                session = null; clearCatalog(); screen = Screen.LOGIN; repo.logout(); feedback = "Email đã thay đổi. Hãy đăng nhập lại."
            } else if (current.role == Role.CUSTOMER && current.emailVerifiedAt == null) {
                awaitVerification(current.email)
            } else {
                current.serverTime?.let(::recordClock)
                session = current
            }
        }
    }
    fun google() {
        if (loading || screen != Screen.LOGIN) return
        if (repository is MockAccountAdapter) notice = Notice("Chức năng sẽ được bổ sung", "Google Login trong test adapter không tạo phiên thật.")
        else { pendingGoogleEmail = null; loading = true; googleRequested = true }
    }
    fun googleFailed(canceled: Boolean) { googleRequested = false; loading = false; pendingGoogleEmail = null; if (!canceled) { feedback = "Không lấy được thông tin Google. Hãy thử lại."; if (session != null) notice = Notice("Google", feedback) } }
    fun googleSuccess(token: String) {
        val email = pendingGoogleEmail; pendingGoogleEmail = null; googleRequested = false
        run(force = true) { if (email == null) signedIn(repo.google(token)) else { val message = repo.changeEmail(email, null, token); dialog = null; notice = Notice("Xác nhận email mới", message) } }
    }
    fun profileAction(feature: String) {
        if (session == null || screen != Screen.PROFILE || loading) return
        if (feature == "help") { notice = Notice("Trợ giúp", "Các chức năng phim/đặt vé sẽ được bổ sung theo tiến độ của đồ án."); return }
        if (feature == "password" && session?.hasPassword == false) { notice = Notice("Tài khoản Google", "Mật khẩu được quản lý bên Google. Tài khoản này không có mật khẩu Cineplex."); return }
        if (repository is MockAccountAdapter) notice = Notice("Chức năng sẽ được bổ sung", "Test adapter không cập nhật máy chủ.") else { feedback = ""; dialog = feature }
    }
    fun forgot() { if (!loading) { feedback = ""; dialog = "forgot" } }
    fun saveName(name: String) { if (name.isBlank() || name.trim().length > 100) { feedback = "Họ tên phải có 1–100 ký tự."; return }; run { session = repo.edit(name); dialog = null } }
    fun sendForgot(email: String) {
        if (!Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$").matches(email.trim())) { feedback = "Email chưa đúng định dạng."; return }
        run { val message = repo.forgot(email); dialog = null; notice = Notice("Kiểm tra email", message) }
    }
    fun resend() { val email = if (screen == Screen.VERIFY_EMAIL) verificationEmail else session?.email ?: form.email; if (email.isNotBlank()) run { val message = repo.resend(email); if (screen == Screen.VERIFY_EMAIL) { feedback = message; success = true } else notice = Notice("Kiểm tra email", message) } }
    fun password(current: String, replacement: String, confirm: String) {
        if (current.isEmpty() || replacement.length !in 8..128 || replacement != confirm) { feedback = "Kiểm tra mật khẩu hiện tại, mật khẩu mới 8–128 ký tự và xác nhận."; return }
        run { val message = repo.changePassword(current, replacement); session = null; clearCatalog(); screen = Screen.LOGIN; dialog = null; repo.logout(); feedback = message; success = true }
    }
    fun email(value: String, password: String) {
        if (!Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$").matches(value.trim())) { feedback = "Email chưa đúng định dạng."; return }
        if (session?.hasPassword == false) { pendingGoogleEmail = repo.normalizeEmail(value); loading = true; googleRequested = true }
        else run { val message = repo.changeEmail(value, password, null); dialog = null; notice = Notice("Xác nhận email mới", message) }
    }
    fun avatar(bytes: ByteArray, mime: String) { run { session = repo.avatar(bytes, mime) } }
    fun deleteAvatar() { run { session = repo.deleteAvatar() } }
    fun avatarError() { notice = Notice("Ảnh không hợp lệ", "Hãy chọn JPEG/PNG/WebP không quá 5 MB và thử lại.") }
    fun coming(feature: String) { notice = Notice("Sắp ra mắt", if (feature == "Đặt vé") "Tính năng đặt vé đang được chuẩn bị. Bạn có thể tiếp tục khám phá các bộ phim." else "Mục $feature đang được chuẩn bị. Hãy quay lại sau nhé.") }
    fun terms(privacy: Boolean) {
        notice = if (privacy) Notice("Chính sách bảo mật", "Tài khoản/profile được xử lý bởi backend qua kết nối bảo mật. Mật khẩu Cineplex chỉ lưu dạng hash; refresh token trên thiết bị được mã hóa bằng Android Keystore và không sao lưu. Không ghi mật khẩu hoặc token vào log.")
        else Notice("Điều khoản sử dụng — mẫu", "Bạn dùng tài khoản để đặt vé và quản lý vé. Hãy cung cấp thông tin chính xác và bảo vệ thông tin đăng nhập. Đây là nội dung minh họa, chưa phải điều khoản chính thức.")
    }
}
