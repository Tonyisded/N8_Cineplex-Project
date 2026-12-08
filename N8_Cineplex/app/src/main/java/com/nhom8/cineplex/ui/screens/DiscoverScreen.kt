package com.nhom8.cineplex.ui.screens

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nhom8.cineplex.data.*
import com.nhom8.cineplex.model.*
import com.nhom8.cineplex.ui.CineplexViewModel
import com.nhom8.cineplex.ui.components.*
import com.nhom8.cineplex.ui.theme.CineplexColors as C

private val GoldAccent = Color(0xFFB4690E)
private val GoldTint = Color(0xFFFFF6E5)
private val GoldBorder = Color(0xFFF3D59B)
private val QuoteBg = Color(0xFFFAF7F2)
private val VerifiedBg = Color(0xFFEAF6EF)

@Composable
internal fun DiscoverHeader(
    vm: CineplexViewModel,
    onSelectGenre: (String) -> Unit,
) {
    val catalog = vm.discoverCatalog
    val countsByGenre = remember(catalog, vm.discoverMovies) {
        if (catalog != null) {
            catalog.genres.associate { group ->
                group.label to group.movies.count { it.availability == "NOW_SHOWING" }
            }
        } else {
            emptyMap()
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Khám phá phim đáng xem", style = MaterialTheme.typography.headlineMedium)
            val sourceLine = buildString {
                append("Phim đang chiếu theo từng thể loại · Nguồn đánh giá: ")
                append(catalog?.sourceName ?: "MoMo Cinema")
                formatVietnamDateFromIso(catalog?.syncedAt)?.let { append(" (cập nhật $it)") }
            }
            Text(sourceLine, style = MaterialTheme.typography.bodySmall, color = C.Muted)
        }
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth().testTag("discover-genres"),
        ) {
            items(vm.discoverGenres) { genre ->
                val count = countsByGenre[genre]
                val label = if (genre != "Tất cả" && count != null && count > 0) "$genre ($count)" else genre
                val selected = vm.selectedGenre == genre
                FilterChip(
                    selected = selected,
                    onClick = { onSelectGenre(genre) },
                    label = { Text(label, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = C.Primary,
                        selectedLabelColor = Color.White,
                    ),
                    modifier = Modifier.testTag("discover-genre-${genre.hashCode()}").heightIn(min = 48.dp),
                )
            }
        }
    }
}

internal fun LazyListScope.discoverItems(
    vm: CineplexViewModel,
    onSelectGenre: (String) -> Unit,
    onInspectReviews: (DiscoverMovieItem) -> Unit,
) {
    val sections = vm.filteredDiscoverSections
    val singleGenreMode = vm.selectedGenre != "Tất cả"
    val showDiscoverRecommendations = !singleGenreMode && vm.query.isBlank() &&
        vm.recommendations?.eligible == true &&
        vm.recommendations?.movies?.isNotEmpty() == true

    if (showDiscoverRecommendations) {
        item(key = "discover-recommendations") {
            PersonalizedRecommendationsBlock(
                recommendations = vm.recommendations,
                vm = vm,
                testTagPrefix = "discover-rec",
            )
        }
    }

    if (vm.discoverLoading && sections.isEmpty()) {
        item(key = "discover-loading") {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 2.5.dp)
                Muted("Đang tải gợi ý phim & đánh giá khán giả…")
            }
        }
        return
    }

    if (vm.discoverError.isNotBlank()) {
        item(key = "discover-error") {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = C.Surface,
                border = BorderStroke(1.dp, C.Line),
                modifier = Modifier.fillMaxWidth().testTag("discover-error"),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Chưa tải được dữ liệu đánh giá mới nhất", style = MaterialTheme.typography.titleMedium)
                    Muted(vm.discoverError)
                    ActionButton("Thử lại", vm::refreshDiscover, secondary = true)
                }
            }
        }
    }

    if (sections.isEmpty()) {
        item(key = "discover-empty") {
            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    if (vm.query.isNotBlank()) "Chưa tìm thấy phim phù hợp" else "Chưa có phim gợi ý cho mục này",
                    style = MaterialTheme.typography.headlineMedium,
                )
                Muted(
                    if (vm.query.isNotBlank()) "Thử từ khóa khác hoặc chọn thể loại Tất cả."
                    else "Danh sách gợi ý sẽ tự động cập nhật khi có lịch chiếu và đánh giá mới.",
                )
                if (vm.query.isNotBlank()) {
                    ActionButton("Xóa tìm kiếm", { vm.query = "" }, secondary = true)
                } else if (singleGenreMode) {
                    ActionButton("Xem tất cả thể loại", { onSelectGenre("Tất cả") }, secondary = true)
                }
            }
        }
        return
    }

    if (singleGenreMode) {
        val section = sections.first()
        item(key = "genre-banner-${section.key}") {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = C.Raised,
                modifier = Modifier.fillMaxWidth().testTag("discover-genre-banner-${section.key}"),
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Top phim ${section.label} đáng xem", style = MaterialTheme.typography.titleMedium, color = C.Primary)
                    Text(
                        "${section.movieCount} phim đang chiếu tại N8 Cineplex · Xếp hạng theo điểm đánh giá & mức độ tin cậy của khán giả",
                        style = MaterialTheme.typography.bodySmall,
                        color = C.Muted,
                    )
                }
            }
        }
        itemsIndexed(section.movies, key = { _, item -> "ranked-${section.key}-${item.movie.id}" }) { index, item ->
            DiscoverMovieCard(
                item = item,
                rank = index + 1,
                access = vm.movieBookingAccess(item.movie),
                maxInlineReviews = 2,
                onOpenDetail = { vm.openMovie(item.movie) },
                onOpenTrailer = { vm.openTrailer(item.movie) },
                onInspectReviews = { onInspectReviews(item) },
            )
        }
    } else {
        items(sections, key = { "section-${it.key}" }) { section ->
            DiscoverGenreOverviewSection(
                section = section,
                vm = vm,
                onSeeAll = { onSelectGenre(section.label) },
                onInspectReviews = onInspectReviews,
            )
        }
    }
}

@Composable
private fun DiscoverGenreOverviewSection(
    section: DiscoverGenreGroup,
    vm: CineplexViewModel,
    onSeeAll: () -> Unit,
    onInspectReviews: (DiscoverMovieItem) -> Unit,
) {
    val topPick = section.movies.firstOrNull() ?: return
    val runnerUps = section.movies.drop(1).take(5)
    Column(
        Modifier.fillMaxWidth().testTag("discover-section-${section.key}"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(section.label, style = MaterialTheme.typography.headlineMedium)
                Text(
                    buildString {
                        append("${section.movieCount} phim")
                        if (section.ratedCount > 0) append(" · ${section.ratedCount} phim có đánh giá")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = C.Muted,
                )
            }
            TextButton(
                onClick = onSeeAll,
                modifier = Modifier.heightIn(min = 48.dp).testTag("discover-see-all-${section.key}"),
            ) {
                Text("Xem tất cả ›", fontWeight = FontWeight.SemiBold)
            }
        }

        DiscoverMovieCard(
            item = topPick,
            rank = 1,
            access = vm.movieBookingAccess(topPick.movie),
            maxInlineReviews = 1,
            onOpenDetail = { vm.openMovie(topPick.movie) },
            onOpenTrailer = { vm.openTrailer(topPick.movie) },
            onInspectReviews = { onInspectReviews(topPick) },
        )

        if (runnerUps.isNotEmpty()) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                itemsIndexed(runnerUps, key = { _, item -> "mini-${section.key}-${item.movie.id}" }) { idx, item ->
                    DiscoverCompactCard(
                        item = item,
                        rank = idx + 2,
                        access = vm.movieBookingAccess(item.movie),
                        onClick = { vm.openMovie(item.movie) },
                    )
                }
            }
        }
        HorizontalDivider(color = C.Line)
    }
}

@Composable
private fun DiscoverMovieCard(
    item: DiscoverMovieItem,
    rank: Int,
    access: MovieBookingAccess,
    maxInlineReviews: Int,
    onOpenDetail: () -> Unit,
    onOpenTrailer: () -> Unit,
    onInspectReviews: () -> Unit,
) {
    val movie = item.movie
    val locked = access !is MovieBookingAccess.Allowed
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = C.Surface,
        border = BorderStroke(1.dp, if (rank == 1) GoldBorder else C.Line),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("discover-movie-${movie.id}"),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // Top badges: Rank + Recommendation + Availability
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                RankPill(rank)
                AvailabilityPill(item.availability, item.upcomingShowtimeCount, movie.releaseDate)
                item.recommendationBadge?.takeIf {
                    it != "Đang chiếu tại rạp" && it != "Sắp khởi chiếu"
                }?.let { badge ->
                    Surface(shape = RoundedCornerShape(8.dp), color = GoldTint, border = BorderStroke(1.dp, GoldBorder)) {
                        Text(
                            badge,
                            Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            color = GoldAccent,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }

            // Poster + Title + Rating Summary
            Row(
                Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onOpenDetail),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top,
            ) {
                MoviePoster(movie, Modifier.width(86.dp), grayedOut = locked)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        movie.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = if (locked) C.Muted else C.Text,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        AgeBadge(movie.age, grayedOut = locked)
                        if (movie.minutes > 0) Muted("${movie.minutes} phút")
                        if (locked) {
                            val lockLabel = when (access) {
                                MovieBookingAccess.NeedsCccd -> "Cần CCCD"
                                is MovieBookingAccess.UnderAge -> "Chưa đủ tuổi (${movie.age})"
                                MovieBookingAccess.Allowed -> ""
                            }
                            if (lockLabel.isNotEmpty()) {
                                Text(lockLabel, style = MaterialTheme.typography.labelSmall, color = C.Error)
                            }
                        }
                    }

                    if (movie.ratingScore != null && movie.ratingCount > 0) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text("★", color = GoldAccent, fontSize = 18.sp)
                            Text(
                                "${formatRatingScore(movie.ratingScore)}/10",
                                color = GoldAccent,
                                fontWeight = FontWeight.Bold,
                                fontSize = 16.sp,
                            )
                            Text(
                                "· ${formatRatingCount(movie.ratingCount)} đánh giá",
                                style = MaterialTheme.typography.bodySmall,
                                color = C.Muted,
                            )
                        }
                    } else {
                        Text("Chưa có điểm cộng đồng", style = MaterialTheme.typography.bodySmall, color = C.Muted)
                    }

                    if (movie.ratingTags.isNotEmpty()) {
                        RatingTagChips(movie.ratingTags.take(3))
                    }
                }
            }

            // Inline Vietnamese Audience Reviews
            val inlineReviews = item.featuredReviews.take(maxInlineReviews)
            if (inlineReviews.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    inlineReviews.forEach { review ->
                        AudienceReviewCard(review, compact = true)
                    }
                }
            }

            // Action Footer
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = onOpenDetail,
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = C.Primary),
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                ) {
                    Text(
                        if (item.availability == "NOW_SHOWING") "Chi tiết & Đặt vé" else "Xem chi tiết",
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (item.featuredReviews.isNotEmpty() && item.totalReviews > maxInlineReviews) {
                    OutlinedButton(
                        onClick = onInspectReviews,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, C.Line),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Bình luận (${item.totalReviews})", color = C.Text)
                    }
                } else if (movie.trailerYoutubeId?.matches(Regex("[A-Za-z0-9_-]{11}")) == true) {
                    OutlinedButton(
                        onClick = onOpenTrailer,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, C.Line),
                        modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Xem trailer ${movie.name}" },
                    ) {
                        Text("▷ Trailer", color = C.Primary)
                    }
                }
            }
        }
    }
}

@Composable
private fun DiscoverCompactCard(
    item: DiscoverMovieItem,
    rank: Int,
    access: MovieBookingAccess,
    onClick: () -> Unit,
) {
    val movie = item.movie
    val locked = access !is MovieBookingAccess.Allowed
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = C.Surface,
        border = BorderStroke(1.dp, C.Line),
        modifier = Modifier
            .width(196.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .then(if (locked) Modifier.alpha(0.75f) else Modifier),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RankPill(rank)
                if (movie.ratingScore != null && movie.ratingCount > 0) {
                    Text(
                        "★ ${formatRatingScore(movie.ratingScore)}",
                        color = GoldAccent,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
                MoviePoster(movie, Modifier.width(58.dp), grayedOut = locked)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        movie.name,
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    AvailabilityPill(item.availability, item.upcomingShowtimeCount, movie.releaseDate, compact = true)
                }
            }
            val quote = item.featuredReviews.firstOrNull()
            if (quote != null) {
                Text(
                    "“${quote.content}”",
                    style = MaterialTheme.typography.bodySmall,
                    color = C.Muted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            } else if (movie.ratingCount > 0) {
                Text(
                    "${formatRatingCount(movie.ratingCount)} lượt đánh giá",
                    style = MaterialTheme.typography.bodySmall,
                    color = C.Muted,
                )
            }
        }
    }
}

@Composable
private fun RankPill(rank: Int) {
    val bg = if (rank == 1) C.Primary else C.Raised
    val fg = if (rank == 1) Color.White else C.Text
    Surface(shape = RoundedCornerShape(8.dp), color = bg) {
        Text(
            if (rank == 1) "#1 Đáng xem nhất" else "#$rank",
            Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            color = fg,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun AvailabilityPill(
    availability: String,
    upcomingShowtimeCount: Int,
    releaseDate: String?,
    compact: Boolean = false,
) {
    val (label, bg, fg) = when (availability) {
        "NOW_SHOWING" -> Triple(
            if (!compact && upcomingShowtimeCount > 0) "Đang chiếu · $upcomingShowtimeCount suất" else "Đang chiếu",
            VerifiedBg,
            C.Success,
        )
        "COMING_SOON" -> {
            val formatted = releaseDate?.let { runCatching { displayCalendarDate(it).take(5) }.getOrNull() }
            Triple(
                if (!compact && formatted != null) "Sắp chiếu $formatted" else "Sắp chiếu",
                C.Raised,
                C.Primary,
            )
        }
        else -> Triple("Đã chiếu · Tham khảo", Color(0xFFF3F4F6), C.Muted)
    }
    Surface(shape = RoundedCornerShape(8.dp), color = bg) {
        Text(
            label,
            Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            color = fg,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun RatingTagChips(tags: List<String>) {
    if (tags.isEmpty()) return
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        tags.forEach { tag ->
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = C.Raised,
            ) {
                Text(
                    "#$tag",
                    Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    color = C.Primary,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
    }
}

@Composable
internal fun AudienceReviewCard(
    review: MovieReview,
    compact: Boolean = false,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = QuoteBg,
        border = BorderStroke(1.dp, C.Line.copy(alpha = 0.7f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        review.author,
                        style = MaterialTheme.typography.labelLarge,
                        color = C.Text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (review.verifiedBuyer) {
                        Surface(shape = RoundedCornerShape(6.dp), color = VerifiedBg) {
                            Text(
                                "Đã mua vé",
                                Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                color = C.Success,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
                review.score?.let { score ->
                    Text(
                        "★ ${formatRatingScore(score)}/10",
                        color = GoldAccent,
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
            Text(
                review.content,
                style = MaterialTheme.typography.bodyMedium,
                color = C.Text,
                maxLines = if (compact) 3 else Int.MAX_VALUE,
                overflow = TextOverflow.Ellipsis,
            )
            if (!compact && review.tags.isNotEmpty()) {
                RatingTagChips(review.tags.take(4))
            }
            val dateText = formatVietnamDateFromIso(review.createdAt)
            if (!compact && dateText != null) {
                Text(dateText, style = MaterialTheme.typography.labelSmall, color = C.Muted)
            }
        }
    }
}

@Composable
internal fun DiscoverReviewsDialog(
    item: DiscoverMovieItem,
    onDismiss: () -> Unit,
    onOpenDetail: () -> Unit,
) {
    val movie = item.movie
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(movie.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (movie.ratingScore != null && movie.ratingCount > 0) {
                    Text(
                        "★ ${formatRatingScore(movie.ratingScore)}/10 · ${formatRatingCount(movie.ratingCount)} đánh giá · Nguồn ${movie.ratingSource ?: "MoMo Cinema"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = GoldAccent,
                    )
                }
            }
        },
        text = {
            Column(
                Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                movie.editorialReview?.let { ed ->
                    Surface(shape = RoundedCornerShape(12.dp), color = C.Raised) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Góc nhìn MoMo Cinema", style = MaterialTheme.typography.labelSmall, color = C.Primary, fontWeight = FontWeight.Bold)
                            Text(ed.title, style = MaterialTheme.typography.labelLarge, color = C.Text)
                            Text(ed.summary, style = MaterialTheme.typography.bodySmall, color = C.Muted)
                        }
                    }
                }
                item.featuredReviews.forEach { review ->
                    AudienceReviewCard(review, compact = false)
                }
                if (item.totalReviews > item.featuredReviews.size) {
                    Text(
                        "Mở chi tiết phim để xem đủ ${item.totalReviews} bình luận khán giả.",
                        style = MaterialTheme.typography.bodySmall,
                        color = C.Muted,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onDismiss(); onOpenDetail() }) {
                Text("Xem chi tiết phim")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Đóng") }
        },
    )
}
