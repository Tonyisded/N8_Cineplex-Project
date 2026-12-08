package com.nhom8.cineplex.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nhom8.cineplex.data.formatRatingScore
import com.nhom8.cineplex.model.MovieBookingAccess
import com.nhom8.cineplex.model.PersonalizedRecommendations
import com.nhom8.cineplex.model.RecommendedMovieItem
import com.nhom8.cineplex.ui.CineplexViewModel
import com.nhom8.cineplex.ui.components.AgeBadge
import com.nhom8.cineplex.ui.components.MoviePoster
import com.nhom8.cineplex.ui.theme.CineplexColors as C

private val RatingOverlayBg = Color(0xD91A1A1A)
private val RatingStarGold = Color(0xFFFFD166)

@Composable
internal fun PersonalizedRecommendationsBlock(
    recommendations: PersonalizedRecommendations?,
    vm: CineplexViewModel,
    testTagPrefix: String,
) {
    val movies = recommendations
        ?.takeIf { it.eligible }
        ?.movies
        ?.filter { it.item.availability == "NOW_SHOWING" }
        ?.take(5)
        .orEmpty()
    if (movies.isEmpty()) return

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("$testTagPrefix-section"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            "Có thể bạn sẽ thích",
            style = MaterialTheme.typography.headlineMedium,
            color = C.Text,
        )
        LazyRow(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("$testTagPrefix-row"),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(movies, key = { "$testTagPrefix-${it.movie.id}" }) { recommended ->
                RecommendedMoviePosterCard(
                    recommended = recommended,
                    access = vm.movieBookingAccess(recommended.movie),
                    onClick = { vm.openMovie(recommended.movie) },
                    testTag = "$testTagPrefix-movie-${recommended.movie.id}",
                )
            }
        }
        HorizontalDivider(color = C.Line)
    }
}

@Composable
private fun RecommendedMoviePosterCard(
    recommended: RecommendedMovieItem,
    access: MovieBookingAccess,
    onClick: () -> Unit,
    testTag: String,
) {
    val movie = recommended.movie
    val locked = access !is MovieBookingAccess.Allowed

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = C.Surface,
        border = BorderStroke(1.dp, C.Line),
        modifier = Modifier
            .width(148.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .then(if (locked) Modifier.alpha(0.75f) else Modifier)
            .testTag(testTag),
    ) {
        Column(
            modifier = Modifier.padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(modifier = Modifier.fillMaxWidth()) {
                MoviePoster(
                    movie = movie,
                    modifier = Modifier.fillMaxWidth(),
                    grayedOut = locked,
                )
                val score = movie.ratingScore?.takeIf { it > 0.0 && movie.ratingCount > 0 }
                if (score != null) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(6.dp)
                            .background(RatingOverlayBg, RoundedCornerShape(8.dp))
                            .padding(horizontal = 6.dp, vertical = 3.dp),
                    ) {
                        Text(
                            "★ ${formatRatingScore(score)}",
                            color = RatingStarGold,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    movie.name,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = if (locked) C.Muted else C.Text,
                    maxLines = 2,
                    minLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    AgeBadge(movie.age, grayedOut = locked)
                    if (recommended.item.upcomingShowtimeCount > 0) {
                        Text(
                            "${recommended.item.upcomingShowtimeCount} suất",
                            style = MaterialTheme.typography.bodySmall,
                            color = C.Muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (locked) {
                    val lockText = when (access) {
                        MovieBookingAccess.NeedsCccd -> "Cần xác thực CCCD"
                        is MovieBookingAccess.UnderAge -> "Chưa đủ tuổi (${movie.age})"
                        MovieBookingAccess.Allowed -> ""
                    }
                    if (lockText.isNotEmpty()) {
                        Text(
                            lockText,
                            style = MaterialTheme.typography.labelSmall,
                            color = C.Error,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
