package com.nhom8.cineplex.ui.screens

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.*
import com.nhom8.cineplex.data.*
import com.nhom8.cineplex.model.Movie
import com.nhom8.cineplex.model.MovieBookingAccess
import com.nhom8.cineplex.ui.CineplexViewModel
import com.nhom8.cineplex.ui.components.*
import com.nhom8.cineplex.ui.theme.CineplexColors as C

@Composable
fun DetailShowtimesScreen(vm: CineplexViewModel, movie: Movie) {
    val slots = vm.scheduleSlots
    val access = vm.movieBookingAccess(movie)
    val allowed = access is MovieBookingAccess.Allowed
    val chosen = vm.selectedShowtime?.takeIf { selected -> slots.any { it.id == selected.id && it.totalSeats > 0 && it.availableSeats > 0 } }
    Scaffold(containerColor = C.Surface, topBar = { DetailHeader("Chọn lịch chiếu", vm::back) }, bottomBar = {
        DetailActionBar {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(chosen?.let { "${showtimeRange(it)} · ${displayCalendarDate(vm.catalogDate)} · ${it.auditorium.name}" } ?: "Chưa chọn suất chiếu", fontWeight = FontWeight.SemiBold)
                Button(
                    vm::continueSchedule,
                    Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("continue-showtime"),
                    enabled = allowed && chosen != null && !vm.detailLoading && vm.detailError.isEmpty() && !vm.scheduleChecking,
                    shape = RoundedCornerShape(12.dp)
                ) { Text(if (vm.scheduleChecking) "Đang kiểm tra…" else "Tiếp tục") }
            }
        }
    }) { inset ->
        Column(Modifier.fillMaxSize().padding(inset).verticalScroll(rememberScrollState()).testTag("showtimes-screen")) {
            Row(Modifier.fillMaxWidth().padding(20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                MoviePoster(movie, Modifier.width(56.dp), grayedOut = !allowed)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(movie.name, style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        DetailAgeBadge(movie.age)
                        if (movie.minutes > 0) Text("${movie.minutes} phút", color = C.Muted, fontSize = 14.sp)
                    }
                }
            }
            HorizontalDivider(color = C.Line)
            Column(Modifier.fillMaxWidth().background(C.Background).padding(20.dp)) { DateSelector(vm) }
            HorizontalDivider(color = C.Line)
            Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text("Rạp chiếu", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Text("N8 Cineplex", fontSize = 14.sp)
            }
            HorizontalDivider(color = C.Line)
            when {
                vm.detailLoading -> Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.testTag("schedule-loading")) }
                vm.detailError.isNotEmpty() -> Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(vm.detailError, color = C.Error, textAlign = TextAlign.Center)
                    TextButton(vm::refreshMovie, Modifier.testTag("schedule-retry")) { Text("Thử lại") }
                }
                slots.isEmpty() -> {
                    val releaseNotice = DetailSchedule.upcomingReleaseNotice(movie, vm.todayDate)
                    Column(Modifier.fillMaxWidth().padding(40.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("▦", fontSize = 32.sp, color = C.Primary)
                        if (releaseNotice != null) Text(releaseNotice, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                        else {
                            Text("Chưa có suất chiếu trong ngày này", style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
                            Text("Hãy chọn một ngày khác.", color = C.Muted, textAlign = TextAlign.Center)
                        }
                    }
                }
                else -> slots.groupBy { it.format to it.presentationLabel.orEmpty() }.values.sortedBy { it.minOf { slot -> slot.startAt } }.forEach { group ->
                    Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(scheduleFormat(group.first()), fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        BoxWithConstraints(Modifier.fillMaxWidth()) {
                            val columns = ((maxWidth + 8.dp) / (96.dp * LocalDensity.current.fontScale + 8.dp)).toInt().coerceIn(1, 3)
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                group.chunked(columns).forEach { row ->
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        row.forEach { slot ->
                                            val selected = chosen?.id == slot.id
                                            val available = allowed && slot.totalSeats > 0 && slot.availableSeats > 0
                                            Surface(
                                                onClick = { vm.chooseShowtime(slot.id) },
                                                enabled = available && !vm.scheduleChecking,
                                                color = if (selected) C.Raised else if (!available) C.Background else C.Surface,
                                                shape = RoundedCornerShape(8.dp),
                                                border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) C.Primary else C.Line),
                                                modifier = Modifier.weight(1f).heightIn(min = 104.dp).testTag("schedule-slot-${slot.id}").semantics { contentDescription = "Suất ${showtimeRange(slot)}, ${slot.auditorium.name}, ${seatSummary(slot)}" }
                                            ) {
                                                Column(Modifier.padding(7.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                                                    Text(showtimeRange(slot), fontWeight = FontWeight.SemiBold, color = if (selected) C.Primary else if (!available) C.Muted else C.Text, fontSize = 13.sp)
                                                    Text(slot.auditorium.name, fontSize = 12.sp, color = C.Muted)
                                                    Text(if (slot.totalSeats == 0) "Chưa có dữ liệu ghế" else if (slot.availableSeats <= 0) "Hết vé" else if (selected) "✓ Đã chọn" else seatSummary(slot), fontSize = 11.sp, color = if (selected) C.Primary else C.Muted)
                                                }
                                            }
                                        }
                                        repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                                    }
                                }
                            }
                        }
                    }
                    HorizontalDivider(color = C.Line)
                }
            }
        }
    }
    if (vm.cccdVerifySheet) CccdVerificationSheet(vm)
}

private fun scheduleFormat(slot: ShowtimeDto): String {
    val format = when (slot.format) {
        "STANDARD_2D" -> "2D"
        "STANDARD_3D" -> "3D"
        "IMAX_2D" -> "IMAX 2D"
        "IMAX_3D" -> "IMAX 3D"
        "SCREENX" -> "SCREENX"
        "GOLD_CLASS" -> "GOLD CLASS"
        else -> slot.format
    }
    return format + slot.presentationLabel?.let { " · $it" }.orEmpty()
}
