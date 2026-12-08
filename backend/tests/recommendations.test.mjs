import "reflect-metadata";
import test from "node:test";
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import { Test } from "@nestjs/testing";
import { AuthService } from "../dist/auth/auth.service.js";
import { JwtGuard, RoleGuard } from "../dist/auth/guards.js";
import { PrismaService } from "../dist/prisma.service.js";
import { RecommendationsController } from "../dist/catalog/recommendations.controller.js";
import {
  MAX_RECOMMENDED_MOVIES,
  PRIMARY_GENRE_QUOTA,
  buildPersonalizedRecommendations,
  computeGenreAffinities,
  computeHotScore,
} from "../dist/catalog/recommendations.js";

function mkMovie(overrides = {}) {
  return {
    id: randomUUID(),
    title: "Phim Đang Chiếu",
    originalTitle: null,
    posterUrl: "https://example.invalid/poster.jpg",
    durationMinutes: 110,
    synopsis: "Tóm tắt phim",
    ageRating: "T13",
    genre: "Hành động",
    language: "Tiếng Việt",
    sourceUrl: `https://www.cgv.vn/default/${randomUUID()}.html`,
    releaseDate: new Date("2026-12-01T00:00:00Z"),
    director: "Đạo diễn",
    cast: "Diễn viên",
    trailerYoutubeId: null,
    ratingScore: "8.5",
    ratingCount: 300,
    verifiedRatingCount: 250,
    ratingSource: "MOMO",
    ratingSourceUrl: null,
    ratingTags: ["Đáng xem"],
    reviewsJson: null,
    reviewsSyncedAt: new Date("2026-12-08T08:00:00Z"),
    availability: "NOW_SHOWING",
    upcomingShowtimeCount: 8,
    nextShowtimeAt: new Date("2026-12-08T15:00:00Z"),
    ...overrides,
  };
}

test("new customer with no paid tickets gets eligible=false and empty movies", () => {
  const res = buildPersonalizedRecommendations([], [mkMovie()]);
  assert.equal(res.eligible, false);
  assert.equal(res.totalWatchedMovies, 0);
  assert.deepEqual(res.movies, []);
});

test("recommendations return a single flat list of at most 5 NOW_SHOWING unwatched movies from top 2 genres without duplicates, rank, or reason", () => {
  const now = new Date("2026-12-08T12:00:00Z");
  const watchedActionId = randomUUID();
  const watchedFamilyId = randomUUID();
  const watchedComedyId = randomUUID();

  // History: Action #1 (2 recent movies), Family #2 (2 recent movies, slightly earlier), Comedy #3 (1 older movie).
  const history = [
    {
      movieId: watchedActionId,
      genre: "Hành động",
      purchasedAt: new Date("2026-12-07T10:00:00Z"),
    },
    {
      movieId: randomUUID(),
      genre: "Hành động",
      purchasedAt: new Date("2026-12-02T10:00:00Z"),
    },
    {
      movieId: watchedFamilyId,
      genre: "Gia đình",
      purchasedAt: new Date("2026-12-06T10:00:00Z"),
    },
    {
      movieId: randomUUID(),
      genre: "Gia đình",
      purchasedAt: new Date("2026-11-28T10:00:00Z"),
    },
    {
      movieId: watchedComedyId,
      genre: "Hài",
      purchasedAt: new Date("2026-08-01T10:00:00Z"),
    },
  ];

  const watchedAction = mkMovie({
    id: watchedActionId,
    title: "Đã Mua Hành Động",
    genre: "Hành động",
    ratingScore: "9.9",
    ratingCount: 9999,
  });
  const sharedActionFamily = mkMovie({
    title: "Hành Động Gia Đình Hot",
    genre: "Hành động, Gia đình",
    ratingScore: "9.2",
    ratingCount: 1800,
  });
  const action2 = mkMovie({
    title: "Hành Động 2",
    genre: "Hành động",
    ratingScore: "8.8",
    ratingCount: 800,
  });
  const action3 = mkMovie({
    title: "Hành Động 3",
    genre: "Hành động",
    ratingScore: "8.4",
    ratingCount: 400,
  });
  const action4 = mkMovie({
    title: "Hành Động 4",
    genre: "Hành động",
    ratingScore: "7.5",
    ratingCount: 100,
  });
  const actionComingSoon = mkMovie({
    title: "Hành Động Sắp Chiếu",
    genre: "Hành động",
    availability: "COMING_SOON",
    upcomingShowtimeCount: 0,
    ratingScore: "9.8",
    ratingCount: 5000,
  });
  const familyArchive = mkMovie({
    title: "Gia Đình Đã Ngừng Chiếu",
    genre: "Gia đình",
    availability: "ARCHIVE",
    upcomingShowtimeCount: 0,
    ratingScore: "9.7",
    ratingCount: 5000,
  });
  const family1 = mkMovie({
    title: "Gia Đình 1",
    genre: "Gia đình",
    ratingScore: "9.5",
    ratingCount: 2500,
  });
  const family2 = mkMovie({
    title: "Gia Đình 2",
    genre: "Gia đình",
    ratingScore: "8.6",
    ratingCount: 300,
  });
  const family3 = mkMovie({
    title: "Gia Đình 3",
    genre: "Gia đình",
    ratingScore: "8.1",
    ratingCount: 150,
  });
  const comedyOnly = mkMovie({
    title: "Hài Độc Lập",
    genre: "Hài",
    ratingScore: "9.9",
    ratingCount: 9000,
  });

  const soldSeatsByMovieId = new Map([
    [family2.id, 120], // High N8 booking heat boosts Gia Đình 2 over Gia Đình 3
  ]);

  const result = buildPersonalizedRecommendations(
    history,
    [
      watchedAction,
      sharedActionFamily,
      action2,
      action3,
      action4,
      actionComingSoon,
      familyArchive,
      family1,
      family2,
      family3,
      comedyOnly,
    ],
    { now, soldSeatsByMovieId },
  );

  assert.equal(result.eligible, true);
  assert.equal(result.totalWatchedMovies, 5);
  assert.equal("sections" in result, false);
  assert.equal(result.movies.length, MAX_RECOMMENDED_MOVIES);

  const ids = result.movies.map((m) => m.id);
  // Deduplicated
  assert.equal(new Set(ids).size, ids.length);
  // Watched, coming soon, archive, and #3 genre-only movies are excluded
  assert.equal(ids.includes(watchedActionId), false);
  assert.equal(ids.includes(actionComingSoon.id), false);
  assert.equal(ids.includes(familyArchive.id), false);
  assert.equal(ids.includes(comedyOnly.id), false);
  // Exact 3 Action + 2 Family curated blend
  assert.equal(ids.includes(sharedActionFamily.id), true);
  assert.equal(ids.includes(action2.id), true);
  assert.equal(ids.includes(action3.id), true);
  assert.equal(ids.includes(family1.id), true);
  assert.equal(ids.includes(family2.id), true);
  assert.equal(ids.includes(action4.id), false);
  assert.equal(ids.includes(family3.id), false);

  for (const movie of result.movies) {
    assert.equal("rank" in movie, false);
    assert.equal("reason" in movie, false);
    assert.equal(movie.availability, "NOW_SHOWING");
  }
  assert.ok(computeHotScore(8.8, 120, 8) > computeHotScore(8.8, 0, 8));
});

test("single favorite genre caps cleanly at 3 hot movies", () => {
  const now = new Date("2026-12-08T12:00:00Z");
  const history = [
    {
      movieId: randomUUID(),
      genre: "Hành động",
      purchasedAt: new Date("2026-12-05T10:00:00Z"),
    },
  ];
  const candidates = [1, 2, 3, 4, 5].map((i) =>
    mkMovie({
      title: `Hành Động ${i}`,
      genre: "Hành động",
      ratingScore: String(9.5 - i * 0.2),
      ratingCount: 500,
    }),
  );
  const res = buildPersonalizedRecommendations(history, candidates, { now });
  assert.equal(res.eligible, true);
  assert.equal(res.movies.length, PRIMARY_GENRE_QUOTA);
});

test("skips favorite genre with only watched movies and filters T18 for verified underage customers", () => {
  const now = new Date("2026-12-08T12:00:00Z");
  const watchedRomance = mkMovie({
    title: "Tình Cảm Đã Xem",
    genre: "Tình cảm",
  });
  const history = [
    {
      movieId: watchedRomance.id,
      genre: "Tình cảm",
      purchasedAt: new Date("2026-12-07T10:00:00Z"),
    },
    {
      movieId: randomUUID(),
      genre: "Hoạt hình",
      purchasedAt: new Date("2026-12-01T10:00:00Z"),
    },
  ];

  const t18Anime = mkMovie({
    title: "Anime T18",
    genre: "Hoạt hình",
    ageRating: "T18",
    ratingScore: "9.5",
    ratingCount: 1000,
  });
  const pAnime = mkMovie({
    title: "Anime P",
    genre: "Hoạt hình",
    ageRating: "P",
    ratingScore: "8.4",
    ratingCount: 200,
  });

  const teenUser = {
    role: "CUSTOMER",
    cccdVerifiedAt: new Date("2026-12-01T00:00:00Z"),
    birthDate: new Date("2011-05-10T00:00:00Z"),
  };

  const affinities = computeGenreAffinities(history, now);
  assert.equal(affinities[0].label, "Tình cảm");

  const result = buildPersonalizedRecommendations(
    history,
    [watchedRomance, t18Anime, pAnime],
    { now, user: teenUser },
  );
  assert.deepEqual(
    result.movies.map((m) => m.id),
    [pAnime.id],
  );
});

test("GET /me/recommendations enforces Customer JWT guard, returns Cache-Control no-store, and fast-paths 0-order users", async () => {
  const customerId = randomUUID();
  const newCustomerId = randomUUID();
  const staffId = randomUUID();
  const watchedId = randomUUID();
  const suggestedId = randomUUID();
  let movieQueryCount = 0;

  const module = await Test.createTestingModule({
    controllers: [RecommendationsController],
    providers: [
      JwtGuard,
      RoleGuard,
      {
        provide: AuthService,
        useValue: {
          authenticate: async (token) => {
            if (token === "CUST_PAID") {
              return {
                id: customerId,
                role: "CUSTOMER",
                cccdVerifiedAt: null,
                birthDate: null,
              };
            }
            if (token === "CUST_NEW") {
              return {
                id: newCustomerId,
                role: "CUSTOMER",
                cccdVerifiedAt: null,
                birthDate: null,
              };
            }
            if (token === "STAFF") return { id: staffId, role: "STAFF" };
            throw new Error("INVALID");
          },
        },
      },
      {
        provide: PrismaService,
        useValue: {
          order: {
            findMany: async ({ where }) => {
              if (where.userId === newCustomerId) return [];
              return [
                {
                  createdAt: new Date(),
                  showtime: {
                    movieId: watchedId,
                    movie: { genre: "Hành động" },
                  },
                },
              ];
            },
          },
          movie: {
            findMany: async () => {
              movieQueryCount += 1;
              return [
                {
                  ...mkMovie({
                    id: suggestedId,
                    title: "Siêu Phẩm Hành Động",
                    genre: "Hành động",
                  }),
                  showtimes: [{ startAt: new Date(Date.now() + 3_600_000) }],
                },
              ];
            },
          },
          $queryRaw: async () => [{ movie_id: suggestedId, sold_seats: 25 }],
        },
      },
    ],
  }).compile();

  const app = module.createNestApplication();
  await app.listen(0, "127.0.0.1");
  const url = await app.getUrl();

  try {
    assert.equal((await fetch(`${url}/me/recommendations`)).status, 401);
    assert.equal(
      (
        await fetch(`${url}/me/recommendations`, {
          headers: { authorization: "Bearer STAFF" },
        })
      ).status,
      403,
    );

    const newRes = await fetch(`${url}/me/recommendations`, {
      headers: { authorization: "Bearer CUST_NEW" },
    });
    assert.equal(newRes.status, 200);
    assert.equal(newRes.headers.get("cache-control"), "private, no-store");
    const newBody = await newRes.json();
    assert.equal(newBody.eligible, false);
    assert.deepEqual(newBody.movies, []);
    assert.equal(movieQueryCount, 0);

    const paidRes = await fetch(`${url}/me/recommendations`, {
      headers: { authorization: "Bearer CUST_PAID" },
    });
    assert.equal(paidRes.status, 200);
    const paidBody = await paidRes.json();
    assert.equal(paidBody.eligible, true);
    assert.equal(paidBody.movies.length, 1);
    assert.equal(paidBody.movies[0].id, suggestedId);
    assert.equal("sections" in paidBody, false);
    assert.equal("rank" in paidBody.movies[0], false);
    assert.equal(movieQueryCount, 1);
  } finally {
    await app.close();
  }
});
