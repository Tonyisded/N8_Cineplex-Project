package com.nhom8.cineplex.ui.screens

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import com.nhom8.cineplex.ui.CineplexViewModel
import com.nhom8.cineplex.data.*
import com.nhom8.cineplex.ui.components.*
import com.nhom8.cineplex.ui.theme.CineplexColors as C
import kotlinx.coroutines.launch

@Composable
@OptIn(ExperimentalFoundationApi::class)
fun HomeScreen(
    vm: CineplexViewModel,
    grid: LazyListState,
    onSupport: ((SupportEntry) -> Unit)? = null,
    supportSummary: SupportBannerState = SupportBannerState(),
) {
    val scope = rememberCoroutineScope()
    val filtered = if (vm.discover) vm.genreFilteredMovies else vm.filteredMovies
    val showHomeRecommendations = !vm.discover && !vm.soon && vm.query.isBlank() &&
        vm.recommendations?.eligible == true &&
        vm.recommendations?.movies?.isNotEmpty() == true
    var inspectedReviews by remember { mutableStateOf<com.nhom8.cineplex.model.DiscoverMovieItem?>(null) }
    val selectDiscoverGenre: (String) -> Unit = { genre ->
        vm.selectGenre(genre)
        scope.launch { grid.animateScrollToItem(0) }
    }
    LaunchedEffect(vm.discover) { grid.scrollToItem(0) }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().imePadding()) {
            LazyColumn(state = grid,modifier = Modifier.weight(1f).testTag("movie-schedules"),contentPadding = PaddingValues(16.dp),verticalArrangement = Arrangement.spacedBy(16.dp)) {
                item(key = "header") {
                    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Row(Modifier.fillMaxWidth(),verticalAlignment = Alignment.CenterVertically,horizontalArrangement = Arrangement.SpaceBetween) {
                            CineplexLogo(88.dp)
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (onSupport != null) {
                                    SupportHeaderButton(supportSummary, onClick = { onSupport(SupportEntry()) })
                                }
                                Avatar(vm::account, session = vm.session)
                            }
                        }
                        if (!vm.discover) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Muted("Xin chào, ${vm.session?.name.orEmpty()}")
                                Text("Hôm nay, bạn muốn xem gì?",style = MaterialTheme.typography.headlineMedium)
                            }
                        }
                        SearchField(vm.query,{ vm.query = it })
                        if (onSupport != null && supportSummary.hasOpen) {
                            HomeSupportReminderBanner(supportSummary, onOpen = onSupport)
                        }
                        if (vm.session?.needsCccdVerification == true) {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = Color(0xFFFEF2F2),
                                border = BorderStroke(1.5.dp, C.Error),
                                modifier = Modifier.fillMaxWidth().testTag("home-cccd-banner")
                            ) {
                                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("Chưa xác thực độ tuổi (CCCD)", color = C.Error, fontWeight = FontWeight.Bold)
                                    Text(
                                        "Hiện bạn chỉ đặt được phim nhãn P. Các phim khác đang bị khóa cho tới khi bạn quét chip CCCD một lần.",
                                        color = C.Text,
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Button(
                                            onClick = vm::openCccdVerifySheet,
                                            colors = ButtonDefaults.buttonColors(containerColor = C.Error),
                                            shape = RoundedCornerShape(10.dp),
                                            modifier = Modifier.testTag("home-cccd-verify-btn")
                                        ) { Text("Xác thực ngay", color = Color.White, fontWeight = FontWeight.SemiBold) }
                                        TextButton(onClick = vm::account) { Text("Vào Tài khoản", color = C.Error) }
                                    }
                                }
                            }
                        }
                        if (vm.discover) {
                            DiscoverHeader(vm, selectDiscoverGenre)
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                                PrototypeTabs(listOf("Đang chiếu","Sắp chiếu"),if(vm.soon) 1 else 0,{ vm.soon = it == 1 })
                            }
                        }
                    }
                }
                if (showHomeRecommendations) {
                    item(key = "home-recommendations") {
                        PersonalizedRecommendationsBlock(
                            recommendations = vm.recommendations,
                            vm = vm,
                            testTagPrefix = "home-rec",
                        )
                    }
                }
                if (!vm.soon && !vm.discover) stickyHeader(key = "schedule-filters") {
                    Column(Modifier.fillMaxWidth().background(C.Background).padding(vertical = 8.dp),verticalArrangement = Arrangement.spacedBy(8.dp)) { DateSelector(vm); TimeSelector(vm) }
                }
                if (!vm.discover) item(key = "banner") {
                    val firstMovieIndex = when {
                        vm.soon -> 2
                        showHomeRecommendations -> 4
                        else -> 3
                    }
                    CinemaBanner(browse = { scope.launch { val last = grid.layoutInfo.totalItemsCount - 1; if (last >= 0) grid.animateScrollToItem(firstMovieIndex.coerceAtMost(last)) } })
                }
                if (vm.discover) {
                    discoverItems(
                        vm = vm,
                        onSelectGenre = selectDiscoverGenre,
                        onInspectReviews = { inspectedReviews = it },
                    )
                } else {
                    items(filtered,key = { it.id }) { movie ->
                        val access = vm.movieBookingAccess(movie)
                        if (vm.soon) ComingSoonCard(movie,{ vm.openMovie(movie) },{ vm.openTrailer(movie) }, access)
                        else MovieScheduleCard(movie,vm.slotsFor(movie.id),{ vm.openMovie(movie) },{ vm.openTrailer(movie) },vm::showSlot, access)
                    }
                    if (vm.soon) {
                        if (vm.soonLoading) item { Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) { CircularProgressIndicator(); Muted("Đang tải phim…") } }
                        else if (vm.soonError.isNotBlank()) item { Column(verticalArrangement = Arrangement.spacedBy(16.dp)) { Muted(vm.soonError); ActionButton("Thử lại", { vm.refreshComingSoon() }) } }
                        else if (filtered.isEmpty()) item {
                            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                                Text(if (vm.query.isNotBlank()) "Chưa tìm thấy phim" else "Chưa có phim sắp chiếu",style = MaterialTheme.typography.headlineMedium)
                                Muted(if (vm.query.isNotBlank()) "Thử tên phim khác." else "Danh sách phim sắp chiếu sẽ được cập nhật khi có lịch khởi chiếu mới.")
                                if(vm.query.isNotBlank()) ActionButton("Xóa tìm kiếm",{ vm.query = "" },secondary = true)
                            }
                        }
                    }
                    else if(vm.catalogLoading) item { Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) { CircularProgressIndicator(); Muted("Đang tải phim…") } }
                    else if(vm.catalogError.isNotBlank()) item { Column(verticalArrangement = Arrangement.spacedBy(16.dp)) { Muted(vm.catalogError); ActionButton("Thử lại", { vm.refreshCatalog() }) } }
                    else if(filtered.isEmpty()) item {
                        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            val hasUpcoming = vm.movies.any { vm.slotsFor(it.id,false).isNotEmpty() }
                            val hasMatchingTime = vm.movies.any { vm.slotsFor(it.id).isNotEmpty() }
                            val message = when {
                                !hasUpcoming && vm.catalogDate == vm.todayDate -> "Hôm nay không còn suất chiếu sắp tới."
                                !hasUpcoming -> "Chưa có lịch chiếu cho ngày ${displayCalendarDate(vm.catalogDate.ifBlank { vm.todayDate })}"
                                !hasMatchingTime -> "Không có suất trong khung giờ đã chọn."
                                else -> "Chưa tìm thấy phim"
                            }
                            Text(message,style = MaterialTheme.typography.headlineMedium)
                            Muted("Thử tên phim khác, khung giờ khác hoặc chọn ngày khác.")
                            if(vm.query.isNotBlank()) ActionButton("Xóa tìm kiếm",{ vm.query = "" },secondary = true)
                        }
                    }
                }
            }
            if (vm.scheduleChecking) {
                LinearProgressIndicator(Modifier.fillMaxWidth().testTag("home-showtime-checking"))
            }
            CustomerBottomBar(
                vm = vm,
                selectedIndex = if (vm.discover) 1 else 0,
                onReselectHome = { scope.launch { grid.animateScrollToItem(0) } },
                onReselectDiscover = { scope.launch { grid.animateScrollToItem(0) } },
            )
        }
    }
    inspectedReviews?.let { item ->
        DiscoverReviewsDialog(
            item = item,
            onDismiss = { inspectedReviews = null },
            onOpenDetail = { vm.openMovie(item.movie) },
        )
    }
    if (vm.cccdVerifySheet) CccdVerificationSheet(vm)
}

@Composable
private fun TimeSelector(vm: CineplexViewModel) {
    LazyRow(Modifier.fillMaxWidth().testTag("time-windows"),horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(timeWindows.size) { index ->
            FilterChip(vm.timeWindow == index,{ vm.selectTimeWindow(index) },label = { Text(timeWindows[index]) },colors = FilterChipDefaults.filterChipColors(selectedContainerColor = C.Primary,selectedLabelColor = androidx.compose.ui.graphics.Color.White),modifier = Modifier.heightIn(min = 48.dp).testTag("time-window-$index"))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DateSelector(vm: CineplexViewModel) {
    val selected = vm.catalogDate.ifBlank { vm.todayDate }
    val dates = vm.catalogDateChoices
    val row = rememberLazyListState()
    var picker by remember { mutableStateOf(false) }
    LaunchedEffect(selected, dates) {
        val index = dates.indexOf(selected)
        if(index >= 0) row.animateScrollToItem(index)
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(),verticalAlignment = Alignment.CenterVertically,horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Ngày xem: ${displayCalendarDate(selected)}",style = MaterialTheme.typography.titleSmall)
            TextButton({ picker = true },Modifier.heightIn(min = 48.dp).testTag("open-date-picker")) {
                CineplexIcon("calendar"); Spacer(Modifier.width(8.dp)); Text("Chọn ngày")
            }
        }
        LazyRow(state = row,modifier = Modifier.fillMaxWidth().testTag("catalog-dates"),horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(dates,key = { it }) { date ->
                FilterChip(selected == date,{ vm.selectCatalogDate(date) },label = {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(if(date == vm.todayDate) "Hôm nay" else calendarWeekday(date))
                        Text(displayCalendarDate(date).take(5))
                    }
                },colors = FilterChipDefaults.filterChipColors(selectedContainerColor = C.Primary,selectedLabelColor = androidx.compose.ui.graphics.Color.White),modifier = Modifier.heightIn(min = 48.dp).widthIn(min = 80.dp).testTag("catalog-date-$date").semantics { contentDescription = "Chọn ngày ${displayCalendarDate(date)}" })
            }
        }
    }
    if(picker) {
        val state = rememberDatePickerState(initialSelectedDateMillis = calendarDateMillis(selected),selectableDates = object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long) = calendarDate(utcTimeMillis) >= vm.todayDate
            override fun isSelectableYear(year: Int) = year >= vm.todayDate.take(4).toInt()
        })
        DatePickerDialog(onDismissRequest = { picker = false },confirmButton = {
            TextButton({ state.selectedDateMillis?.let { vm.selectCatalogDate(calendarDate(it)) }; picker = false },enabled = state.selectedDateMillis?.let { calendarDate(it) >= vm.todayDate } == true) { Text("Xem lịch") }
        },dismissButton = { TextButton({ picker = false }) { Text("Hủy") } }) { DatePicker(state) }
    }
}

@Composable
private fun SearchField(value: String, change: (String) -> Unit) {
    BasicTextField(value,change,singleLine = true,modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Tìm kiếm phim" },
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = C.Text),cursorBrush = SolidColor(C.Primary),keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        decorationBox = { inner ->
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).background(C.Surface,RoundedCornerShape(12.dp)).border(1.dp,C.Line,RoundedCornerShape(12.dp)).padding(start = 16.dp,end = 4.dp),verticalAlignment = Alignment.CenterVertically,horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CineplexIcon("search")
                Box(Modifier.weight(1f)) { if(value.isEmpty()) Text("Tìm tên phim bạn muốn xem",color = C.Muted); inner() }
                if(value.isNotEmpty()) IconButton(onClick = { change("") },modifier = Modifier.size(48.dp).semantics { contentDescription = "Xóa tìm kiếm" }) { CineplexIcon("close") }
                else Spacer(Modifier.width(12.dp))
            }
        }
    )
}
