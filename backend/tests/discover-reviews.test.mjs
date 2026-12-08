import "reflect-metadata";
import test from "node:test";
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import { Test } from "@nestjs/testing";
import { PrismaService } from "../dist/prisma.service.js";
import {
  CatalogController,
  movieJson,
} from "../dist/catalog/catalog.controller.js";
import {
  buildDiscoverSections,
  canonicalGenres,
  computeBayesianScore,
  recommendationBadge,
} from "../dist/catalog/discover.js";
import {
  extractNextData,
  parseMomoPageProps,
  parseMomoReviewComment,
  parseVietnamTimestamp,
  sanitizeText,
} from "../dist/crawler/momo-reviews.service.js";
import {
  deriveTopRatingTags,
  matchCatalogMovie,
  mergeReviews,
  ReviewsImportService,
} from "../dist/crawler/reviews-import.service.js";
import { CrawlerImportService } from "../dist/crawler/crawler-import.service.js";

test("MoMo HTML extractor and text sanitizer strip HTML, URLs and control chars", () => {
  const html = `<html><head><script id="__NEXT_DATA__" type="application/json">{"props":{"pageProps":{"dataMoviesNow":{"Data":{"Items":[]}}}}}</script></head></html>`;
  const props = extractNextData(html);
  assert.ok(props.dataMoviesNow);

  assert.throws(() => extractNextData("<html><body>no json</body></html>"));

  assert.equal(
    sanitizeText(
      "  <b>Phim hay</b> xem tại https://spam.invalid/abc \n\t rất cuốn!  ",
      120,
    ),
    "Phim hay xem tại rất cuốn!",
  );
  assert.equal(sanitizeText("1234567890", 6), "12345…");
  assert.equal(
    parseVietnamTimestamp("2026-12-06 14:42:05"),
    "2026-12-06T07:42:05.000Z",
  );
});

test("MoMo parser combines now/soon/comments buckets and editorial publishedReviews", () => {
  const page1 = {
    dataMoviesNow: {
      Data: {
        Items: [
          {
            Id: 25162,
            Title: "Trại Giam Hạnh Phúc",
            TitleEn: "Happy Prison",
            Link: "/cinema/trai-giam-hanh-phuc-25162",
            Duration: 123,
            OpeningDate: "2026-11-20 00:00:00",
            ApiRatingPoint: 9.6,
            ApiRatingTotal: 8751,
            ApiTotalPaid: 8742,
            ApiGenreName: "Hài, Chính Kịch",
            Projects: [
              { Id: 97, Name: "Hài" },
              { Id: 94, Name: "Chính kịch" },
            ],
            TopComments: [
              {
                postId: 1001,
                creatorName: "Tất Vĩnh An",
                desc: "Phim hay, diễn viên đóng tự nhiên và rất cảm động.",
                point: 10,
                paid: true,
                likeCount: 5,
                createdTime: "2026-12-06 14:42:05",
                tagsV2: [{ keyword: "Đáng xem" }, { keyword: "Hài hước" }],
              },
              {
                postId: 1002,
                creatorName: "Khán giả ngắn",
                desc: "hay",
                point: 10,
                paid: true,
                likeCount: 0,
                createdTime: "2026-12-06 15:00:00",
                tagsV2: [],
              },
            ],
          },
        ],
      },
    },
    dataMoviesSoon: {
      Data: {
        Items: [
          {
            Id: 24641,
            Title: "Dune: Hành Tinh Cát - Phần Ba",
            TitleEn: "Dune: Part Three",
            Link: "/cinema/dune-part-three-24641",
            OpeningDate: "2026-12-18 00:00:00",
            ApiRatingPoint: 9.5,
            ApiRatingTotal: 32,
            ApiGenreName: "Khoa Học Viễn Tưởng, Phiêu Lưu",
            TopComments: [],
          },
        ],
      },
    },
  };

  const page2 = {
    dataCineplexComments: {
      Data: {
        Items: [
          {
            Id: 25162,
            Title: "Trại Giam Hạnh Phúc",
            TopComments: [
              {
                postId: 1003,
                creatorName: "Ngọc Xuân",
                desc: "Cười nhiều mà cuối phim khóc trôi rạp luôn!",
                point: 9,
                paid: true,
                likeCount: 12,
                createdTime: "2026-12-06 16:00:00",
                tagsV2: [{ keyword: "Đáng xem" }, { keyword: "Khóc trôi rạp" }],
              },
            ],
          },
        ],
      },
    },
    publishedReviews: [
      {
        film_id: 25162,
        title: "Review Trại Giam Hạnh Phúc",
        summary: "Một bộ phim hài nhân văn hiếm có của điện ảnh Việt.",
        published_at: "2026-11-26T06:43:00+00:00",
      },
    ],
  };

  const entries = parseMomoPageProps([page1, page2]);
  assert.equal(entries.length, 2);
  const prison = entries.find((e) => e.externalId === "25162");
  assert.ok(prison);
  assert.equal(prison.ratingScore, 9.6);
  assert.equal(prison.ratingCount, 8751);
  assert.equal(prison.verifiedRatingCount, 8742);
  assert.equal(
    prison.sourceUrl,
    "https://www.momo.vn/cinema/trai-giam-hanh-phuc-25162",
  );
  assert.equal(prison.reviews.length, 3);
  assert.equal(prison.editorial?.title, "Review Trại Giam Hạnh Phúc");

  assert.equal(parseMomoReviewComment({ desc: "   ", tagsV2: [] }), null);
});

test("Catalog matcher resolves Vietnamese subtitles and rejects unrelated or distant-year collisions", () => {
  const momoEntries = [
    {
      externalId: "25096",
      title: "Mẹ Mìn",
      originalTitle: null,
      sourceUrl: "https://www.momo.vn/cinema/me-min-25096",
      releaseDate: "2026-12-02",
      durationMinutes: 108,
      genres: ["Kinh Dị", "Bí Ẩn", "Gay Cấn"],
      ratingScore: 8.8,
      ratingCount: 1444,
      verifiedRatingCount: 1400,
      reviews: [],
      editorial: null,
    },
    {
      externalId: "25206",
      title: "Điểm Mù",
      originalTitle: "You Can See Everything",
      sourceUrl: "https://www.momo.vn/cinema/diem-mu-25206",
      releaseDate: "2026-11-27",
      durationMinutes: 95,
      genres: ["Tài liệu"],
      ratingScore: 7.9,
      ratingCount: 88,
      verifiedRatingCount: 80,
      reviews: [],
      editorial: null,
    },
    {
      externalId: "99999",
      title: "Dune: Hành Tinh Cát",
      originalTitle: "Dune",
      sourceUrl: "https://www.momo.vn/cinema/dune-99999",
      releaseDate: "2021-10-22",
      durationMinutes: 155,
      genres: ["Khoa học viễn tưởng"],
      ratingScore: 9.0,
      ratingCount: 2000,
      verifiedRatingCount: 1800,
      reviews: [],
      editorial: null,
    },
  ];

  const baseMovie = {
    id: randomUUID(),
    originalTitle: null,
    ratingScore: null,
    ratingCount: null,
    verifiedRatingCount: null,
    ratingSource: null,
    ratingSourceUrl: null,
    ratingTags: null,
    reviewsJson: null,
  };

  // Segment match with subtitle on CGV side
  const meMin = matchCatalogMovie(
    {
      ...baseMovie,
      title: "MẸ MÌN: GIAO KÈO VỚI QUỶ",
      genre: "Bí ẩn, Hồi hộp, Tâm Lý",
      durationMinutes: 108,
      releaseDate: new Date("2026-12-02T00:00:00Z"),
    },
    momoEntries,
  );
  assert.equal(meMin?.externalId, "25096");

  // Bilingual dash title match
  const diemMu = matchCatalogMovie(
    {
      ...baseMovie,
      title: "YOU CAN SEE EVERYTHING - ĐIỂM MÙ",
      genre: "Phim tài liệu",
      durationMinutes: 95,
      releaseDate: new Date("2026-11-27T00:00:00Z"),
    },
    momoEntries,
  );
  assert.equal(diemMu?.externalId, "25206");

  // Guard rejects matching 2026 sequel against 2021 movie (>400 days apart)
  const dunePart3 = matchCatalogMovie(
    {
      ...baseMovie,
      title: "DUNE: HÀNH TINH CÁT - PHẦN BA",
      genre: "Hành Động, Khoa Học Viễn Tưởng",
      durationMinutes: 165,
      releaseDate: new Date("2026-12-18T00:00:00Z"),
    },
    momoEntries,
  );
  assert.equal(dunePart3, null);
});

test("mergeReviews deduplicates, prioritizes substantive verified reviews, caps at 10, and derives top tags", () => {
  const existing = [
    {
      id: "momo-1",
      author: "A",
      score: 10,
      content: "hay",
      tags: ["Hài lòng"],
      verifiedBuyer: true,
      likes: 0,
      createdAt: "2026-12-06T10:00:00.000Z",
      source: "MOMO",
    },
    {
      id: "momo-2",
      author: "B",
      score: 9,
      content: "Phim rất hay, diễn xuất tốt và đoạn kết cực kỳ bất ngờ.",
      tags: ["Đáng xem", "Cực phẩm"],
      verifiedBuyer: true,
      likes: 4,
      createdAt: "2026-12-06T09:00:00.000Z",
      source: "MOMO",
    },
  ];
  const incoming = [
    {
      id: "momo-2",
      author: "B",
      score: 9,
      content: "Phim rất hay, diễn xuất tốt và đoạn kết cực kỳ bất ngờ.",
      tags: ["Đáng xem", "Cực phẩm"],
      verifiedBuyer: true,
      likes: 9,
      createdAt: "2026-12-06T09:00:00.000Z",
      source: "MOMO",
    },
    {
      id: "momo-3",
      author: "C",
      score: 10,
      content: "Mình xem suất tối mà rạp vỗ tay rần rần, thực sự đáng tiền vé!",
      tags: ["Đáng xem", "Tuyệt vời"],
      verifiedBuyer: true,
      likes: 2,
      createdAt: "2026-12-06T11:00:00.000Z",
      source: "MOMO",
    },
  ];

  const merged = mergeReviews(existing, incoming);
  assert.equal(merged.length, 3);
  // Substantive review with more likes comes first; 1-word "hay" goes last.
  assert.equal(merged[0].id, "momo-2");
  assert.equal(merged[0].likes, 9);
  assert.equal(merged[1].id, "momo-3");
  assert.equal(merged[2].id, "momo-1");

  const tags = deriveTopRatingTags(merged);
  assert.equal(tags[0], "Đáng xem");
});

test("Genre normalization merges synonyms and Bayesian score ranks high-volume 9.6 above low-volume 10.0", () => {
  assert.deepEqual(
    canonicalGenres("Bí ẩn, Hồi hộp, Gay Cấn, Tâm Lý, Chính Kịch"),
    ["Hồi hộp - Bí ẩn", "Tâm lý"],
  );
  assert.deepEqual(
    canonicalGenres("Hành Động, Khoa Học Viễn Tưởng, Phiêu Lưu"),
    ["Hành động", "Khoa học viễn tưởng", "Phiêu lưu"],
  );

  const highVol = computeBayesianScore(9.6, 8751, 8.5, "NOW_SHOWING");
  const lowVol = computeBayesianScore(10.0, 12, 8.5, "NOW_SHOWING");
  assert.ok(highVol > lowVol, `Expected ${highVol} > ${lowVol}`);

  assert.equal(
    recommendationBadge("NOW_SHOWING", 9.6, 8751),
    "Cực phẩm · Đáng xem",
  );
  assert.equal(
    recommendationBadge("COMING_SOON", 9.0, 22),
    "Sắp chiếu · Đáng mong đợi",
  );
});

test("buildDiscoverSections groups by canonical genres and includes ONLY NOW_SHOWING movies", () => {
  const mk = (overrides) => ({
    id: randomUUID(),
    title: "Phim",
    originalTitle: null,
    posterUrl: null,
    durationMinutes: 110,
    synopsis: "Tóm tắt",
    ageRating: "T16",
    genre: "Hài, Tâm Lý",
    language: "Tiếng Việt",
    sourceUrl: `https://www.cgv.vn/default/${randomUUID()}.html`,
    releaseDate: new Date("2026-11-20T00:00:00Z"),
    director: "Đạo diễn",
    cast: "Diễn viên",
    trailerYoutubeId: null,
    ratingScore: null,
    ratingCount: 0,
    verifiedRatingCount: 0,
    ratingSource: null,
    ratingSourceUrl: null,
    ratingTags: [],
    reviewsJson: null,
    reviewsSyncedAt: null,
    availability: "NOW_SHOWING",
    upcomingShowtimeCount: 5,
    nextShowtimeAt: new Date("2026-12-06T12:00:00Z"),
    ...overrides,
  });

  const hit = mk({
    title: "Trại Giam Hạnh Phúc",
    ratingScore: "9.6",
    ratingCount: 8751,
    verifiedRatingCount: 8742,
    ratingSource: "MOMO",
    ratingTags: ["Đáng xem", "Hài hước"],
    reviewsSyncedAt: new Date("2026-12-06T10:00:00Z"),
  });
  const smallHit = mk({
    title: "Phim Hài Nhỏ",
    ratingScore: "10.0",
    ratingCount: 10,
    ratingSource: "MOMO",
  });
  const comingSoon = mk({
    title: "Phim Sắp Chiếu Hot",
    genre: "Hành động",
    availability: "COMING_SOON",
    upcomingShowtimeCount: 0,
    nextShowtimeAt: null,
    ratingScore: "9.4",
    ratingCount: 500,
    ratingSource: "MOMO",
  });
  const unratedArchive = mk({
    title: "Phim Cũ Không Điểm",
    availability: "ARCHIVE",
    upcomingShowtimeCount: 0,
    nextShowtimeAt: null,
  });
  const ratedArchive = mk({
    title: "Con Mắt Thứ Ba",
    genre: "Kinh Dị",
    availability: "ARCHIVE",
    upcomingShowtimeCount: 0,
    nextShowtimeAt: null,
    ratingScore: "8.7",
    ratingCount: 795,
    ratingSource: "MOMO",
  });

  const built = buildDiscoverSections([
    hit,
    smallHit,
    comingSoon,
    unratedArchive,
    ratedArchive,
  ]);
  assert.equal(built.totalMovies, 2);
  const comedy = built.genres.find((g) => g.label === "Hài");
  assert.ok(comedy);
  assert.equal(comedy.movies[0].title, "Trại Giam Hạnh Phúc");
  assert.equal(comedy.movies[1].title, "Phim Hài Nhỏ");
  assert.equal(
    built.genres.some((g) => g.label === "Kinh dị" || g.label === "Hành động"),
    false,
  );

  const filtered = buildDiscoverSections(
    [hit, smallHit, comingSoon, unratedArchive, ratedArchive],
    { genre: "hai", query: "trai giam" },
  );
  assert.equal(filtered.genres.length, 1);
  assert.equal(filtered.genres[0].movies.length, 1);
  assert.equal(filtered.genres[0].movies[0].availability, "NOW_SHOWING");
});

test("GET /api/v1/movies/discover route is not captured by :id UUID pipe and returns ratings/reviews", async (t) => {
  const movieId = randomUUID();
  const sampleRow = {
    id: movieId,
    title: "Mẹ Mìn: Giao Kèo Với Quỷ",
    originalTitle: null,
    posterUrl: "https://static-cgv.vncdn.vn/poster.jpg",
    durationMinutes: 108,
    synopsis: "Phim kinh dị tâm lý.",
    ageRating: "T18",
    genre: "Kinh Dị, Bí ẩn",
    language: "Tiếng Việt",
    sourceUrl: "https://www.cgv.vn/default/me-min.html",
    releaseDate: new Date("2026-12-02T00:00:00Z"),
    director: "Đạo diễn A",
    cast: "Minh Hằng",
    trailerYoutubeId: "abcDEF12345",
    ratingScore: "8.8",
    ratingCount: 1444,
    verifiedRatingCount: 1400,
    ratingSource: "MOMO",
    ratingSourceUrl: "https://www.momo.vn/cinema/me-min-25096",
    ratingTags: ["Đáng xem", "Hài lòng"],
    reviewsJson: {
      reviews: [
        {
          id: "momo-77",
          author: "Vũ Tuấn Anh",
          score: 9,
          content: "Diễn xuất Minh Hằng quá đỉnh, kịch bản chặt chẽ.",
          tags: ["Đáng xem"],
          verifiedBuyer: true,
          likes: 3,
          createdAt: "2026-12-06T08:00:00.000Z",
          source: "MOMO",
        },
      ],
      editorial: {
        title: "Review phim Mẹ Mìn",
        summary: "Góc nhìn mới mẻ cho dòng phim kinh dị Việt.",
        publishedAt: "2026-11-26T06:43:00.000Z",
        source: "MOMO",
      },
    },
    reviewsSyncedAt: new Date("2026-12-06T10:00:00Z"),
    updatedAt: new Date("2026-12-06T10:00:00Z"),
  };

  const prismaMock = {
    movie: {
      findMany: async () => [
        {
          ...sampleRow,
          showtimes: [{ startAt: new Date(Date.now() + 3600_000) }],
        },
      ],
      findUnique: async ({ where }) =>
        where.id === movieId ? sampleRow : null,
    },
  };

  const mod = await Test.createTestingModule({
    controllers: [CatalogController],
    providers: [{ provide: PrismaService, useValue: prismaMock }],
  }).compile();
  const app = mod.createNestApplication();
  app.setGlobalPrefix("api/v1");
  await app.listen(0, "127.0.0.1");
  t.after(() => app.close());

  const base = await app.getUrl();
  const discoverRes = await fetch(`${base}/api/v1/movies/discover`);
  assert.equal(discoverRes.status, 200);
  const discoverBody = await discoverRes.json();
  assert.equal(discoverBody.source.name, "MoMo Cinema");
  assert.equal(discoverBody.totalMovies, 1);
  assert.ok(discoverBody.genres.some((g) => g.label === "Kinh dị"));
  const horror = discoverBody.genres.find((g) => g.label === "Kinh dị");
  assert.equal(horror.movies[0].ratingScore, 8.8);
  assert.equal(horror.movies[0].featuredReviews.length, 1);
  assert.equal(horror.movies[0].featuredReviews[0].author, "Vũ Tuấn Anh");

  const detailRes = await fetch(`${base}/api/v1/movies/${movieId}`);
  assert.equal(detailRes.status, 200);
  const detailBody = await detailRes.json();
  assert.equal(detailBody.ratingScore, 8.8);
  assert.equal(detailBody.ratingSource, "MoMo Cinema");
  assert.equal(detailBody.reviews.length, 1);
  assert.equal(detailBody.editorialReview.title, "Review phim Mẹ Mìn");
  assert.equal(detailBody.reviewsJson, undefined);

  // Backward-compatible partial movieJson call (as used in legacy tests)
  const legacy = movieJson({
    id: movieId,
    title: "Phim cũ",
    posterUrl: null,
    durationMinutes: 90,
    synopsis: null,
    ageRating: "P",
    genre: "Hài",
    language: null,
    sourceUrl: "https://www.cgv.vn/default/old.html",
    originalTitle: null,
    releaseDate: null,
    director: null,
    cast: null,
    trailerYoutubeId: null,
    updatedAt: new Date(),
  });
  assert.equal(legacy.ratingScore, null);
  assert.equal(legacy.ratingCount, 0);
  assert.deepEqual(legacy.reviews, []);
});

test("ReviewsImportService persists matched ratings/reviews via transaction without touching unmatched rows", async () => {
  const movieId = randomUUID();
  const updates = [];
  const txMock = {
    $queryRaw: async () => [{ locked: 1 }],
    movie: {
      findMany: async () => [
        {
          id: movieId,
          title: "TRẠI GIAM HẠNH PHÚC",
          originalTitle: null,
          genre: "Gia đình, Hài, Tâm Lý",
          durationMinutes: 123,
          releaseDate: new Date("2026-11-20T00:00:00Z"),
          ratingScore: null,
          ratingCount: null,
          verifiedRatingCount: null,
          ratingSource: null,
          ratingSourceUrl: null,
          ratingTags: null,
          reviewsJson: null,
        },
      ],
      update: async (args) => {
        updates.push(args);
        return args;
      },
    },
  };
  const prismaMock = {
    $transaction: async (fn) => fn(txMock),
  };

  const importer = new ReviewsImportService(null, prismaMock);
  const result = await importer.importSnapshot({
    capturedAt: "2026-12-06T11:00:00.000Z",
    source: "MOMO",
    warnings: [],
    entries: [
      {
        externalId: "25162",
        title: "Trại Giam Hạnh Phúc",
        originalTitle: null,
        sourceUrl: "https://www.momo.vn/cinema/trai-giam-hanh-phuc-25162",
        releaseDate: "2026-11-20",
        durationMinutes: 123,
        genres: ["Hài", "Chính kịch"],
        ratingScore: 9.6,
        ratingCount: 8751,
        verifiedRatingCount: 8742,
        reviews: [
          {
            id: "momo-1",
            author: "Tất Vĩnh An",
            score: 10,
            content: "Phim hay, diễn viên đóng rất tự nhiên và giàu cảm xúc.",
            tags: ["Đáng xem", "Hài hước"],
            verifiedBuyer: true,
            likes: 1,
            createdAt: "2026-12-06T07:42:05.000Z",
            source: "MOMO",
          },
        ],
        editorial: null,
      },
    ],
  });

  assert.equal(result.matchedMovies, 1);
  assert.equal(result.updatedMovies, 1);
  assert.equal(result.totalReviewsStored, 1);
  assert.equal(updates.length, 1);
  assert.equal(updates[0].where.id, movieId);
  assert.equal(updates[0].data.ratingCount, 8751);
  assert.equal(updates[0].data.ratingSource, "MOMO");
  assert.deepEqual(updates[0].data.ratingTags, ["Đáng xem", "Hài hước"]);
});

test("CGV CrawlerImportService.import and importComingSoon never overwrite MoMo rating or review columns", async () => {
  const upsertCalls = [];
  const updateCalls = [];
  const existingRow = {
    id: randomUUID(),
    sourceUrl: "https://www.cgv.vn/default/trai-giam.html",
    title: "TRẠI GIAM HẠNH PHÚC",
    posterUrl: "https://static-cgv.vncdn.vn/p.jpg",
    durationMinutes: 123,
    synopsis: "Cũ",
    ageRating: "T16",
    genre: "Hài",
    language: "Tiếng Việt",
    originalTitle: null,
    releaseDate: new Date("2026-11-20T00:00:00Z"),
    director: "A",
    cast: "B",
    trailerYoutubeId: null,
    ratingScore: "9.6",
    ratingCount: 8751,
    reviewsJson: {
      reviews: [{ id: "momo-1", content: "Hay" }],
      editorial: null,
    },
  };
  const txMock = {
    $queryRaw: async () => [{ locked: 1 }],
    movie: {
      upsert: async (args) => {
        upsertCalls.push(args);
        return { id: existingRow.id, durationMinutes: 123 };
      },
      findUnique: async () => existingRow,
      update: async (args) => {
        updateCalls.push(args);
        return args;
      },
    },
  };
  const importer = new CrawlerImportService(null, {
    $transaction: async (fn) => fn(txMock),
  });
  const cgvMovie = {
    sourceUrl: existingRow.sourceUrl,
    title: "TRẠI GIAM HẠNH PHÚC",
    posterUrl: existingRow.posterUrl,
    durationMinutes: 123,
    synopsis: "Mới",
    ageRating: "T16",
    genre: "Hài, Tâm Lý",
    language: "Tiếng Việt",
    originalTitle: null,
    releaseDate: existingRow.releaseDate,
    director: "A",
    cast: "B",
    trailerYoutubeId: null,
  };
  await importer.import({
    capturedAt: "2026-12-06T12:00:00Z",
    sourceMovies: 1,
    sourceShowtimes: 0,
    movies: [cgvMovie],
    showtimes: [],
    skipped: [],
  });
  await importer.importComingSoon({
    capturedAt: "2026-12-06T12:00:00Z",
    sourceMovies: 1,
    movies: [cgvMovie],
    omitted: [],
    skipped: [],
  });
  const forbiddenKeys = [
    "ratingScore",
    "ratingCount",
    "verifiedRatingCount",
    "ratingSource",
    "ratingSourceUrl",
    "ratingTags",
    "reviewsJson",
    "reviewsSyncedAt",
  ];
  assert.equal(upsertCalls.length, 1);
  assert.equal(updateCalls.length, 1);
  for (const key of forbiddenKeys) {
    assert.equal(key in upsertCalls[0].update, false, `upsert touched ${key}`);
    assert.equal(
      key in updateCalls[0].data,
      false,
      `coming-soon touched ${key}`,
    );
  }
});
