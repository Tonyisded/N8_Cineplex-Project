import type {
  EditorialReviewSummary,
  StoredMovieReview,
  StoredReviewsPayload,
} from "../crawler/momo-reviews.service.js";

export type DiscoverAvailability = "NOW_SHOWING" | "COMING_SOON" | "ARCHIVE";

const GENRE_ALIASES: [RegExp, string][] = [
  [/^(?:hanh dong|action)$/u, "Hành động"],
  [/^(?:kinh di|horror)$/u, "Kinh dị"],
  [/^(?:hai|hai huoc|comedy)$/u, "Hài"],
  [/^(?:hoat hinh|animation|anime)$/u, "Hoạt hình"],
  [/^(?:tam ly|chinh kich|drama)$/u, "Tâm lý"],
  [/^(?:tinh cam|lang man|romance)$/u, "Tình cảm"],
  [/^(?:phieu luu|adventure)$/u, "Phiêu lưu"],
  [
    /^(?:khoa hoc vien tuong|khoa hoc - vien tuong|vien tuong|sci fi|scifi|science fiction)$/u,
    "Khoa học viễn tưởng",
  ],
  [/^(?:gia dinh|family)$/u, "Gia đình"],
  [
    /^(?:hoi hop|gay can|bi an|trinh tham|thriller|mystery|suspense)$/u,
    "Hồi hộp - Bí ẩn",
  ],
  [/^(?:than thoai|gia tuong|fantasy)$/u, "Thần thoại - Giả tưởng"],
  [/^(?:hinh su|toi pham|crime)$/u, "Hình sự"],
  [/^(?:phim tai lieu|tai lieu|documentary)$/u, "Tài liệu"],
  [/^(?:nhac kich|am nhac|musical|music)$/u, "Nhạc kịch"],
  [/^(?:lich su|chien tranh|tieu su|history|war|biography)$/u, "Lịch sử"],
  [/^(?:truyen hinh thuc te|reality)$/u, "Truyền hình thực tế"],
];

export function stripVietnamese(value: string): string {
  return value
    .toLowerCase()
    .normalize("NFD")
    .replace(/\p{M}+/gu, "")
    .replace(/đ/g, "d")
    .replace(/[^a-z0-9]+/g, " ")
    .trim();
}

export function canonicalGenreLabel(raw: string): string | null {
  const cleaned = raw.replace(/\s+/g, " ").trim();
  if (!cleaned) return null;
  const key = stripVietnamese(cleaned);
  if (!key) return null;
  for (const [pattern, label] of GENRE_ALIASES) {
    if (pattern.test(key)) return label;
  }
  return cleaned.charAt(0).toUpperCase() + cleaned.slice(1);
}

export function canonicalGenres(rawGenre: string | null | undefined): string[] {
  if (!rawGenre) return [];
  const labels: string[] = [];
  const seen = new Set<string>();
  for (const part of rawGenre.split(/[,·|/]/)) {
    const label = canonicalGenreLabel(part);
    if (label && !seen.has(label)) {
      seen.add(label);
      labels.push(label);
    }
  }
  return labels;
}

export function genreSlug(label: string): string {
  return stripVietnamese(label).replace(/\s+/g, "-") || "khac";
}

export function toNumericScore(value: unknown): number | null {
  if (value === null || value === undefined) return null;
  const num = Number(value);
  if (!Number.isFinite(num) || num <= 0 || num > 10) return null;
  return Math.round(num * 10) / 10;
}

export function readRatingTags(raw: unknown): string[] {
  if (!Array.isArray(raw)) return [];
  return raw
    .filter(
      (item): item is string =>
        typeof item === "string" && item.trim().length > 0,
    )
    .map((item) => item.trim())
    .slice(0, 6);
}

export function readStoredReviews(raw: unknown): StoredReviewsPayload {
  const parseList = (list: unknown[]): StoredMovieReview[] =>
    list
      .filter(
        (item): item is Record<string, unknown> =>
          Boolean(item) && typeof item === "object",
      )
      .map((item): StoredMovieReview | null => {
        const id = typeof item.id === "string" ? item.id.trim() : "";
        const content =
          typeof item.content === "string" ? item.content.trim() : "";
        if (!id || !content) return null;
        return {
          id,
          author:
            typeof item.author === "string" && item.author.trim()
              ? item.author.trim()
              : "Khán giả MoMo",
          score: toNumericScore(item.score),
          content,
          tags: Array.isArray(item.tags)
            ? item.tags.filter(
                (t): t is string =>
                  typeof t === "string" && t.trim().length > 0,
              )
            : [],
          verifiedBuyer: item.verifiedBuyer === true,
          likes:
            typeof item.likes === "number" &&
            Number.isFinite(item.likes) &&
            item.likes > 0
              ? Math.floor(item.likes)
              : 0,
          createdAt:
            typeof item.createdAt === "string" && item.createdAt.trim()
              ? item.createdAt.trim()
              : null,
          source: "MOMO",
        };
      })
      .filter((item): item is StoredMovieReview => item !== null);

  if (Array.isArray(raw)) {
    return { reviews: parseList(raw), editorial: null };
  }
  if (raw && typeof raw === "object") {
    const obj = raw as Record<string, unknown>;
    const reviews = Array.isArray(obj.reviews) ? parseList(obj.reviews) : [];
    const ed = obj.editorial;
    let editorial: EditorialReviewSummary | null = null;
    if (ed && typeof ed === "object") {
      const e = ed as Record<string, unknown>;
      const title = typeof e.title === "string" ? e.title.trim() : "";
      const summary = typeof e.summary === "string" ? e.summary.trim() : "";
      if (title || summary) {
        editorial = {
          title: title || "Góc nhìn MoMo Cinema",
          summary: summary || title,
          publishedAt:
            typeof e.publishedAt === "string" && e.publishedAt.trim()
              ? e.publishedAt.trim()
              : null,
          source: "MOMO",
        };
      }
    }
    return { reviews, editorial };
  }
  return { reviews: [], editorial: null };
}

export function ratingSourceDisplayName(
  code: string | null | undefined,
): string | null {
  if (!code) return null;
  if (code.toUpperCase() === "MOMO") return "MoMo Cinema";
  return code;
}

export function computeBayesianScore(
  ratingScore: number | null,
  ratingCount: number,
  globalMean: number,
  availability: DiscoverAvailability,
): number {
  if (ratingScore === null || ratingCount <= 0) {
    return availability === "NOW_SHOWING"
      ? 1.5
      : availability === "COMING_SOON"
        ? 1.0
        : 0;
  }
  const priorVotes = 50;
  const bayesian =
    (ratingCount / (ratingCount + priorVotes)) * ratingScore +
    (priorVotes / (ratingCount + priorVotes)) * globalMean;
  const availabilityBoost =
    availability === "NOW_SHOWING"
      ? 0.35
      : availability === "COMING_SOON"
        ? 0.08
        : 0;
  return Math.round((bayesian + availabilityBoost) * 100) / 100;
}

export function recommendationBadge(
  availability: DiscoverAvailability,
  ratingScore: number | null,
  ratingCount: number,
): string | null {
  if (ratingScore !== null && ratingScore >= 9.0 && ratingCount >= 100) {
    return "Cực phẩm · Đáng xem";
  }
  if (ratingScore !== null && ratingScore >= 8.5 && ratingCount >= 30) {
    return "Khán giả yêu thích";
  }
  if (
    availability === "COMING_SOON" &&
    ratingScore !== null &&
    ratingScore >= 8.5 &&
    ratingCount > 0
  ) {
    return "Sắp chiếu · Đáng mong đợi";
  }
  if (ratingScore !== null && ratingScore >= 7.8 && ratingCount > 0) {
    return "Đáng xem";
  }
  if (availability === "NOW_SHOWING") return "Đang chiếu tại rạp";
  if (availability === "COMING_SOON") return "Sắp khởi chiếu";
  return null;
}

export type DiscoverMovieInput = {
  id: string;
  title: string;
  originalTitle: string | null;
  posterUrl: string | null;
  durationMinutes: number;
  synopsis: string | null;
  ageRating: string;
  genre: string | null;
  language: string | null;
  sourceUrl: string;
  releaseDate: Date | null;
  director: string | null;
  cast: string | null;
  trailerYoutubeId: string | null;
  ratingScore: unknown;
  ratingCount: number | null;
  verifiedRatingCount: number | null;
  ratingSource: string | null;
  ratingSourceUrl: string | null;
  ratingTags: unknown;
  reviewsJson: unknown;
  reviewsSyncedAt: Date | null;
  availability: DiscoverAvailability;
  upcomingShowtimeCount: number;
  nextShowtimeAt: Date | null;
};

export type DiscoverMovieResponse = {
  id: string;
  title: string;
  originalTitle: string | null;
  posterUrl: string | null;
  durationMinutes: number;
  synopsis: string | null;
  ageRating: string;
  genre: string | null;
  genres: string[];
  language: string | null;
  sourceUrl: string;
  releaseDate: string | null;
  director: string | null;
  cast: string | null;
  trailerYoutubeId: string | null;
  availability: DiscoverAvailability;
  upcomingShowtimeCount: number;
  nextShowtimeAt: string | null;
  ratingScore: number | null;
  ratingCount: number;
  verifiedRatingCount: number;
  ratingSource: string | null;
  ratingSourceUrl: string | null;
  ratingTags: string[];
  recommendationScore: number;
  recommendationBadge: string | null;
  featuredReviews: StoredMovieReview[];
  totalReviews: number;
  editorialReview: EditorialReviewSummary | null;
};

export type DiscoverGenreSection = {
  key: string;
  label: string;
  movieCount: number;
  ratedCount: number;
  movies: DiscoverMovieResponse[];
};

export function buildDiscoverSections(
  movies: DiscoverMovieInput[],
  options: { genre?: string; query?: string } = {},
): {
  genres: DiscoverGenreSection[];
  syncedAt: string | null;
  totalMovies: number;
} {
  const ratedMovies = movies
    .map((m) => ({
      score: toNumericScore(m.ratingScore),
      count: m.ratingCount ?? 0,
    }))
    .filter((m) => m.score !== null && m.count > 0);
  const globalMean =
    ratedMovies.length > 0
      ? ratedMovies.reduce((sum, m) => sum + (m.score ?? 0), 0) /
        ratedMovies.length
      : 8.2;

  let latestSync: Date | null = null;
  const queryNorm = options.query ? stripVietnamese(options.query) : "";
  const genreFilterLabel = options.genre
    ? canonicalGenreLabel(options.genre)
    : null;
  const genreFilterSlug = options.genre ? genreSlug(options.genre) : null;

  const grouped = new Map<string, DiscoverMovieResponse[]>();
  const uniqueIds = new Set<string>();

  for (const m of movies) {
    if (
      m.reviewsSyncedAt &&
      (!latestSync || m.reviewsSyncedAt.getTime() > latestSync.getTime())
    ) {
      latestSync = m.reviewsSyncedAt;
    }

    const score = toNumericScore(m.ratingScore);
    const count = m.ratingCount ?? 0;

    // Phương án A: include all NOW_SHOWING and COMING_SOON movies, plus ARCHIVE movies
    // from N8 Cineplex DB that carry real audience ratings/reviews.
    if (m.availability === "ARCHIVE" && (score === null || count <= 0)) {
      continue;
    }

    if (queryNorm) {
      const haystack = stripVietnamese(
        `${m.title} ${m.originalTitle ?? ""} ${m.genre ?? ""}`,
      );
      if (!haystack.includes(queryNorm)) continue;
    }

    const labels = canonicalGenres(m.genre);
    const effectiveLabels = labels.length > 0 ? labels : ["Khác"];

    const stored = readStoredReviews(m.reviewsJson);
    const recScore = computeBayesianScore(
      score,
      count,
      globalMean,
      m.availability,
    );
    const item: DiscoverMovieResponse = {
      id: m.id,
      title: m.title,
      originalTitle: m.originalTitle,
      posterUrl: m.posterUrl,
      durationMinutes: m.durationMinutes,
      synopsis: m.synopsis,
      ageRating: m.ageRating,
      genre: m.genre,
      genres: effectiveLabels,
      language: m.language,
      sourceUrl: m.sourceUrl,
      releaseDate: m.releaseDate?.toISOString().slice(0, 10) ?? null,
      director: m.director,
      cast: m.cast,
      trailerYoutubeId: m.trailerYoutubeId,
      availability: m.availability,
      upcomingShowtimeCount: m.upcomingShowtimeCount,
      nextShowtimeAt: m.nextShowtimeAt?.toISOString() ?? null,
      ratingScore: score,
      ratingCount: count,
      verifiedRatingCount: m.verifiedRatingCount ?? 0,
      ratingSource: ratingSourceDisplayName(m.ratingSource),
      ratingSourceUrl: m.ratingSourceUrl,
      ratingTags: readRatingTags(m.ratingTags),
      recommendationScore: recScore,
      recommendationBadge: recommendationBadge(m.availability, score, count),
      featuredReviews: stored.reviews.slice(0, 3),
      totalReviews: stored.reviews.length,
      editorialReview: stored.editorial,
    };

    for (const label of effectiveLabels) {
      if (
        genreFilterLabel &&
        genreFilterLabel !== "Tất cả" &&
        label !== genreFilterLabel &&
        genreSlug(label) !== genreFilterSlug
      ) {
        continue;
      }
      const list = grouped.get(label) ?? [];
      list.push(item);
      grouped.set(label, list);
      uniqueIds.add(item.id);
    }
  }

  const sections: DiscoverGenreSection[] = [...grouped.entries()]
    .map(([label, list]) => {
      list.sort((a, b) => {
        const aRated = a.ratingScore !== null && a.ratingCount > 0 ? 1 : 0;
        const bRated = b.ratingScore !== null && b.ratingCount > 0 ? 1 : 0;
        if (bRated !== aRated) return bRated - aRated;
        if (b.recommendationScore !== a.recommendationScore) {
          return b.recommendationScore - a.recommendationScore;
        }
        if (b.ratingCount !== a.ratingCount)
          return b.ratingCount - a.ratingCount;
        if (b.upcomingShowtimeCount !== a.upcomingShowtimeCount) {
          return b.upcomingShowtimeCount - a.upcomingShowtimeCount;
        }
        return a.title.localeCompare(b.title, "vi") || a.id.localeCompare(b.id);
      });
      return {
        key: genreSlug(label),
        label,
        movieCount: list.length,
        ratedCount: list.filter(
          (x) => x.ratingScore !== null && x.ratingCount > 0,
        ).length,
        movies: list,
      };
    })
    .sort((a, b) => {
      if (a.label === "Khác") return 1;
      if (b.label === "Khác") return -1;
      const aNow = a.movies.filter(
        (m) => m.availability === "NOW_SHOWING",
      ).length;
      const bNow = b.movies.filter(
        (m) => m.availability === "NOW_SHOWING",
      ).length;
      if (b.ratedCount !== a.ratedCount) return b.ratedCount - a.ratedCount;
      if (bNow !== aNow) return bNow - aNow;
      if (b.movieCount !== a.movieCount) return b.movieCount - a.movieCount;
      return a.label.localeCompare(b.label, "vi");
    });

  return {
    genres: sections,
    syncedAt: latestSync?.toISOString() ?? null,
    totalMovies: uniqueIds.size,
  };
}
