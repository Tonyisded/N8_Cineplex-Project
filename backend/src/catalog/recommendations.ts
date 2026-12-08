import {
  ageInVietnam,
  birthDateIso,
  minimumAgeForRating,
  type AgeCheckUser,
} from "../auth/age-policy.js";
import {
  canonicalGenres,
  computeBayesianScore,
  genreSlug,
  ratingSourceDisplayName,
  readRatingTags,
  readStoredReviews,
  recommendationBadge,
  toNumericScore,
  type DiscoverMovieInput,
  type DiscoverMovieResponse,
} from "./discover.js";

export const MAX_FAVORITE_GENRES = 2;
export const PRIMARY_GENRE_QUOTA = 3;
export const SECONDARY_GENRE_QUOTA = 2;
export const MAX_RECOMMENDED_MOVIES = 5;

export type WatchedOrderEntry = {
  movieId: string;
  genre: string | null;
  purchasedAt: Date;
};

export type GenreAffinity = {
  label: string;
  key: string;
  score: number;
  watchedMovieCount: number;
  purchaseCount: number;
  lastPurchasedAt: Date;
};

export type RecommendedMovieItem = DiscoverMovieResponse & {
  hotScore: number;
  soldSeats14d: number;
};

export type PersonalizedRecommendationsResult = {
  eligible: boolean;
  totalWatchedMovies: number;
  movies: RecommendedMovieItem[];
};

export function recencyWeight(purchasedAt: Date, now: Date): number {
  const ageDays = Math.max(
    0,
    (now.getTime() - purchasedAt.getTime()) / 86_400_000,
  );
  if (ageDays <= 30) return 1.35;
  if (ageDays <= 90) return 1.15;
  return 1.0;
}

export function computeHotScore(
  bayesianScore: number,
  soldSeats14d: number,
  upcomingShowtimeCount: number,
): number {
  const bookingHeat = Math.min(
    1.2,
    0.6 * Math.log10(1 + Math.max(0, soldSeats14d)),
  );
  const scheduleHeat = Math.min(0.5, 0.04 * Math.max(0, upcomingShowtimeCount));
  return Math.round((bayesianScore + bookingHeat + scheduleHeat) * 100) / 100;
}

export function computeGenreAffinities(
  history: WatchedOrderEntry[],
  now: Date,
): GenreAffinity[] {
  const map = new Map<
    string,
    {
      score: number;
      movieIds: Set<string>;
      purchaseCount: number;
      lastPurchasedAt: Date;
    }
  >();

  for (const entry of history) {
    const genres = canonicalGenres(entry.genre).filter((g) => g !== "Khác");
    if (!genres.length) continue;
    const recency = recencyWeight(entry.purchasedAt, now);
    genres.forEach((label, idx) => {
      const positionWeight = idx === 0 ? 1.0 : 0.75;
      const existing = map.get(label);
      if (existing) {
        existing.score += recency * positionWeight;
        existing.movieIds.add(entry.movieId);
        existing.purchaseCount += 1;
        if (entry.purchasedAt.getTime() > existing.lastPurchasedAt.getTime()) {
          existing.lastPurchasedAt = entry.purchasedAt;
        }
      } else {
        map.set(label, {
          score: recency * positionWeight,
          movieIds: new Set([entry.movieId]),
          purchaseCount: 1,
          lastPurchasedAt: entry.purchasedAt,
        });
      }
    });
  }

  return [...map.entries()]
    .map(([label, data]) => ({
      label,
      key: genreSlug(label),
      score: Math.round(data.score * 1000) / 1000,
      watchedMovieCount: data.movieIds.size,
      purchaseCount: data.purchaseCount,
      lastPurchasedAt: data.lastPurchasedAt,
    }))
    .sort((a, b) => {
      if (b.score !== a.score) return b.score - a.score;
      if (b.watchedMovieCount !== a.watchedMovieCount) {
        return b.watchedMovieCount - a.watchedMovieCount;
      }
      if (b.lastPurchasedAt.getTime() !== a.lastPurchasedAt.getTime()) {
        return b.lastPurchasedAt.getTime() - a.lastPurchasedAt.getTime();
      }
      return a.label.localeCompare(b.label, "vi");
    });
}

function isAllowedByVerifiedAge(
  ageRating: string,
  user: AgeCheckUser | undefined,
  now: Date,
): boolean {
  if (!user || user.role !== "CUSTOMER") return true;
  const dob = birthDateIso(user.birthDate);
  if (!user.cccdVerifiedAt || !dob) return true;
  const required = minimumAgeForRating(ageRating);
  if (required === null) return true;
  return ageInVietnam(dob, now) >= required;
}

export function buildPersonalizedRecommendations(
  history: WatchedOrderEntry[],
  movies: DiscoverMovieInput[],
  options: {
    now?: Date;
    user?: AgeCheckUser;
    soldSeatsByMovieId?: Map<string, number>;
    maxFavoriteGenres?: number;
    maxMovies?: number;
  } = {},
): PersonalizedRecommendationsResult {
  const now = options.now ?? new Date();
  const maxFavoriteGenres = options.maxFavoriteGenres ?? MAX_FAVORITE_GENRES;
  const maxMovies = options.maxMovies ?? MAX_RECOMMENDED_MOVIES;
  const soldMap = options.soldSeatsByMovieId ?? new Map<string, number>();

  if (!history.length) {
    return { eligible: false, totalWatchedMovies: 0, movies: [] };
  }

  const watchedMovieIds = new Set(history.map((h) => h.movieId));
  const affinities = computeGenreAffinities(history, now);
  if (!affinities.length) {
    return {
      eligible: true,
      totalWatchedMovies: watchedMovieIds.size,
      movies: [],
    };
  }

  const nowShowing = movies.filter(
    (m) =>
      m.availability === "NOW_SHOWING" &&
      !watchedMovieIds.has(m.id) &&
      isAllowedByVerifiedAge(m.ageRating, options.user, now),
  );

  if (!nowShowing.length) {
    return {
      eligible: true,
      totalWatchedMovies: watchedMovieIds.size,
      movies: [],
    };
  }

  const rated = nowShowing
    .map((m) => ({
      score: toNumericScore(m.ratingScore),
      count: m.ratingCount ?? 0,
    }))
    .filter((m) => m.score !== null && m.count > 0);
  const globalMean =
    rated.length > 0
      ? rated.reduce((sum, m) => sum + (m.score ?? 0), 0) / rated.length
      : 8.2;

  const byGenre = new Map<string, RecommendedMovieItem[]>();
  for (const m of nowShowing) {
    const labels = canonicalGenres(m.genre).filter((g) => g !== "Khác");
    if (!labels.length) continue;
    const score = toNumericScore(m.ratingScore);
    const count = m.ratingCount ?? 0;
    const stored = readStoredReviews(m.reviewsJson);
    const bayesianScore = computeBayesianScore(
      score,
      count,
      globalMean,
      "NOW_SHOWING",
    );
    const soldSeats14d = soldMap.get(m.id) ?? 0;
    const hotScore = computeHotScore(
      bayesianScore,
      soldSeats14d,
      m.upcomingShowtimeCount,
    );
    const item: RecommendedMovieItem = {
      id: m.id,
      title: m.title,
      originalTitle: m.originalTitle,
      posterUrl: m.posterUrl,
      durationMinutes: m.durationMinutes,
      synopsis: m.synopsis,
      ageRating: m.ageRating,
      genre: m.genre,
      genres: labels,
      language: m.language,
      sourceUrl: m.sourceUrl,
      releaseDate: m.releaseDate?.toISOString().slice(0, 10) ?? null,
      director: m.director,
      cast: m.cast,
      trailerYoutubeId: m.trailerYoutubeId,
      availability: "NOW_SHOWING",
      upcomingShowtimeCount: m.upcomingShowtimeCount,
      nextShowtimeAt: m.nextShowtimeAt?.toISOString() ?? null,
      ratingScore: score,
      ratingCount: count,
      verifiedRatingCount: m.verifiedRatingCount ?? 0,
      ratingSource: ratingSourceDisplayName(m.ratingSource),
      ratingSourceUrl: m.ratingSourceUrl,
      ratingTags: readRatingTags(m.ratingTags),
      recommendationScore: bayesianScore,
      recommendationBadge: recommendationBadge("NOW_SHOWING", score, count),
      featuredReviews: stored.reviews.slice(0, 3),
      totalReviews: stored.reviews.length,
      editorialReview: stored.editorial,
      hotScore,
      soldSeats14d,
    };

    for (const label of labels) {
      const list = byGenre.get(label) ?? [];
      list.push(item);
      byGenre.set(label, list);
    }
  }

  const activeGenres: GenreAffinity[] = [];
  for (const affinity of affinities) {
    if (activeGenres.length >= maxFavoriteGenres) break;
    if ((byGenre.get(affinity.label)?.length ?? 0) > 0) {
      activeGenres.push(affinity);
    }
  }

  if (!activeGenres.length) {
    return {
      eligible: true,
      totalWatchedMovies: watchedMovieIds.size,
      movies: [],
    };
  }

  const primaryGenre = activeGenres[0]!.label;
  const secondaryGenre = activeGenres[1]?.label ?? null;

  const personalScore = (item: RecommendedMovieItem): number => {
    const inPrimary = item.genres.includes(primaryGenre);
    const inSecondary =
      secondaryGenre !== null && item.genres.includes(secondaryGenre);
    return (
      Math.round(
        (item.hotScore + (inPrimary ? 0.25 : 0) + (inSecondary ? 0.1 : 0)) *
          100,
      ) / 100
    );
  };

  const comparePersonalized = (
    a: RecommendedMovieItem,
    b: RecommendedMovieItem,
  ): number => {
    const pa = personalScore(a);
    const pb = personalScore(b);
    if (pb !== pa) return pb - pa;
    if (b.hotScore !== a.hotScore) return b.hotScore - a.hotScore;
    const aScore = a.ratingScore ?? 0;
    const bScore = b.ratingScore ?? 0;
    if (bScore !== aScore) return bScore - aScore;
    if (b.ratingCount !== a.ratingCount) return b.ratingCount - a.ratingCount;
    if (b.soldSeats14d !== a.soldSeats14d) {
      return b.soldSeats14d - a.soldSeats14d;
    }
    if (b.upcomingShowtimeCount !== a.upcomingShowtimeCount) {
      return b.upcomingShowtimeCount - a.upcomingShowtimeCount;
    }
    return a.title.localeCompare(b.title, "vi") || a.id.localeCompare(b.id);
  };

  const primaryCandidates = [...(byGenre.get(primaryGenre) ?? [])].sort(
    comparePersonalized,
  );
  const secondaryCandidates = secondaryGenre
    ? [...(byGenre.get(secondaryGenre) ?? [])].sort(comparePersonalized)
    : [];

  const picked: RecommendedMovieItem[] = [];
  const pickedIds = new Set<string>();
  const addFrom = (
    candidates: RecommendedMovieItem[],
    quota: number,
  ): number => {
    let added = 0;
    for (const item of candidates) {
      if (added >= quota || picked.length >= maxMovies) break;
      if (pickedIds.has(item.id)) continue;
      pickedIds.add(item.id);
      picked.push(item);
      added += 1;
    }
    return added;
  };

  const primaryCount = addFrom(
    primaryCandidates,
    Math.min(PRIMARY_GENRE_QUOTA, maxMovies),
  );
  if (secondaryGenre !== null) {
    const secondaryAdded = addFrom(secondaryCandidates, SECONDARY_GENRE_QUOTA);
    // If primary genre had fewer than 3 movies, allow secondary genre up to 3 total to fill toward maxMovies.
    if (primaryCount < PRIMARY_GENRE_QUOTA && picked.length < maxMovies) {
      addFrom(
        secondaryCandidates,
        Math.max(0, PRIMARY_GENRE_QUOTA - secondaryAdded),
      );
    }
  }

  picked.sort(comparePersonalized);

  return {
    eligible: true,
    totalWatchedMovies: watchedMovieIds.size,
    movies: picked,
  };
}
