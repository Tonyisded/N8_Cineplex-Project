import { Injectable, Logger } from "@nestjs/common";
import { randomUUID } from "node:crypto";
import { Prisma } from "../generated/prisma/client.js";
import { PrismaService } from "../prisma.service.js";
import {
  canonicalGenres,
  readStoredReviews,
  stripVietnamese,
  toNumericScore,
} from "../catalog/discover.js";
import {
  MomoReviewsService,
  type MomoMovieEntry,
  type MomoReviewsSnapshot,
  type StoredMovieReview,
  type StoredReviewsPayload,
} from "./momo-reviews.service.js";

const MAX_REVIEWS_PER_MOVIE = 10;
const MAX_TAGS_PER_MOVIE = 5;

export type CatalogMovieForMatch = {
  id: string;
  title: string;
  originalTitle: string | null;
  genre: string | null;
  durationMinutes: number;
  releaseDate: Date | null;
  ratingScore: unknown;
  ratingCount: number | null;
  verifiedRatingCount: number | null;
  ratingSource: string | null;
  ratingSourceUrl: string | null;
  ratingTags: unknown;
  reviewsJson: unknown;
};

export function normalizeMovieTitle(raw: string): string {
  const base = stripVietnamese(raw)
    .replace(/\bphim dien anh\b/g, " ")
    .replace(/\bchieu lai\b/g, " ")
    .replace(/\bphien ban dac biet\b/g, " ")
    .replace(/\bban long tieng\b/g, " ")
    .replace(/\bimax\b/g, " ")
    .replace(/\s+/g, " ")
    .trim();
  return base;
}

export function extractTitleSegments(raw: string): string[] {
  const full = normalizeMovieTitle(raw);
  const segments = new Set<string>();
  if (full) segments.add(full);
  for (const part of raw.split(/[:\-–—|]/)) {
    const cleaned = normalizeMovieTitle(part);
    if (cleaned.length >= 4) segments.add(cleaned);
  }
  return [...segments];
}

function tokenSet(normalized: string): Set<string> {
  return new Set(normalized.split(" ").filter((t) => t.length >= 2));
}

function jaccardSimilarity(a: Set<string>, b: Set<string>): number {
  if (a.size === 0 || b.size === 0) return 0;
  let intersection = 0;
  for (const token of a) {
    if (b.has(token)) intersection++;
  }
  const union = a.size + b.size - intersection;
  return union > 0 ? intersection / union : 0;
}

function dateDiffDays(a: Date | null, bIso: string | null): number | null {
  if (!a || !bIso) return null;
  const b = new Date(`${bIso}T00:00:00Z`);
  if (!Number.isFinite(b.getTime())) return null;
  return Math.abs(a.getTime() - b.getTime()) / 86_400_000;
}

function genresOverlap(
  catalogGenre: string | null,
  momoGenres: string[],
): boolean {
  const left = new Set(canonicalGenres(catalogGenre));
  if (left.size === 0 || momoGenres.length === 0) return false;
  const right = canonicalGenres(momoGenres.join(","));
  return right.some((g) => left.has(g));
}

function passesMetadataGuard(
  movie: CatalogMovieForMatch,
  entry: MomoMovieEntry,
): boolean {
  const days = dateDiffDays(movie.releaseDate, entry.releaseDate);
  // Hard reject if both release dates exist and are > 400 days apart (avoids matching sequels/remakes).
  if (days !== null && days > 400) return false;

  const closeRelease = days !== null && days <= 120;
  const closeDuration =
    movie.durationMinutes > 0 &&
    entry.durationMinutes !== null &&
    Math.abs(movie.durationMinutes - entry.durationMinutes) <= 15;
  const sameGenre = genresOverlap(movie.genre, entry.genres);

  if (closeRelease || closeDuration || sameGenre) return true;
  // If neither side has corroborating metadata, allow only when dates weren't contradictory.
  return (
    days === null &&
    (movie.durationMinutes <= 0 || entry.durationMinutes === null) &&
    (!movie.genre || entry.genres.length === 0)
  );
}

export function matchCatalogMovie(
  movie: CatalogMovieForMatch,
  entries: MomoMovieEntry[],
): MomoMovieEntry | null {
  const movieTitles = [movie.title, movie.originalTitle]
    .filter((v): v is string => Boolean(v && v.trim()))
    .map(normalizeMovieTitle)
    .filter((v) => v.length > 0);
  const movieSegments = [movie.title, movie.originalTitle]
    .filter((v): v is string => Boolean(v && v.trim()))
    .flatMap(extractTitleSegments);

  // Tier 1: Exact normalized title/originalTitle match (still rejects >400d release mismatch).
  for (const entry of entries) {
    const entryTitles = [entry.title, entry.originalTitle]
      .filter((v): v is string => Boolean(v && v.trim()))
      .map(normalizeMovieTitle)
      .filter((v) => v.length > 0);
    const exact = movieTitles.some((t) => entryTitles.includes(t));
    if (exact) {
      const days = dateDiffDays(movie.releaseDate, entry.releaseDate);
      if (days === null || days <= 400) return entry;
    }
  }

  // Tier 2: Colon/dash segment match (e.g. "MẸ MÌN: GIAO KÈO VỚI QUỶ" <-> "Mẹ Mìn") + metadata guard.
  let bestSegment: { entry: MomoMovieEntry; length: number } | null = null;
  for (const entry of entries) {
    const entrySegments = [entry.title, entry.originalTitle]
      .filter((v): v is string => Boolean(v && v.trim()))
      .flatMap(extractTitleSegments);
    for (const ms of movieSegments) {
      if (ms.length < 5) continue;
      for (const es of entrySegments) {
        if (es.length < 5) continue;
        if (ms === es && passesMetadataGuard(movie, entry)) {
          if (!bestSegment || ms.length > bestSegment.length) {
            bestSegment = { entry, length: ms.length };
          }
        }
      }
    }
  }
  if (bestSegment) return bestSegment.entry;

  // Tier 3: Token Jaccard >= 0.75 + metadata guard.
  let bestFuzzy: { entry: MomoMovieEntry; score: number } | null = null;
  const movieTokenSets = movieTitles.map(tokenSet).filter((s) => s.size >= 2);
  for (const entry of entries) {
    const entryTokenSets = [entry.title, entry.originalTitle]
      .filter((v): v is string => Boolean(v && v.trim()))
      .map(normalizeMovieTitle)
      .map(tokenSet)
      .filter((s) => s.size >= 2);
    for (const mt of movieTokenSets) {
      for (const et of entryTokenSets) {
        const sim = jaccardSimilarity(mt, et);
        if (sim >= 0.75 && passesMetadataGuard(movie, entry)) {
          if (!bestFuzzy || sim > bestFuzzy.score) {
            bestFuzzy = { entry, score: sim };
          }
        }
      }
    }
  }
  return bestFuzzy?.entry ?? null;
}

function reviewQualityScore(review: StoredMovieReview): number {
  let score = 0;
  if (review.content.length >= 25) score += 40;
  else if (review.content.length >= 12) score += 20;
  else if (review.content.length >= 6) score += 6;
  if (review.verifiedBuyer) score += 25;
  score += Math.min(review.tags.length * 4, 12);
  score += Math.min(review.likes * 3, 15);
  if (review.score !== null) score += 5;
  return score;
}

export function mergeReviews(
  existing: StoredMovieReview[],
  incoming: StoredMovieReview[],
  maxCount = MAX_REVIEWS_PER_MOVIE,
): StoredMovieReview[] {
  const byId = new Map<string, StoredMovieReview>();
  const bySignature = new Map<string, string>();

  const upsert = (item: StoredMovieReview) => {
    const signature = `${stripVietnamese(item.author)}|${stripVietnamese(item.content).slice(0, 80)}`;
    const prevId = byId.has(item.id) ? item.id : bySignature.get(signature);
    if (!prevId) {
      byId.set(item.id, item);
      bySignature.set(signature, item.id);
      return;
    }
    const prev = byId.get(prevId);
    if (!prev) {
      byId.set(item.id, item);
      bySignature.set(signature, item.id);
      return;
    }
    // Keep richer / fresher metadata while preserving stable id.
    const merged: StoredMovieReview = {
      ...prev,
      score: item.score ?? prev.score,
      content:
        item.content.length >= prev.content.length
          ? item.content
          : prev.content,
      tags: item.tags.length >= prev.tags.length ? item.tags : prev.tags,
      verifiedBuyer: prev.verifiedBuyer || item.verifiedBuyer,
      likes: Math.max(prev.likes, item.likes),
      createdAt: item.createdAt ?? prev.createdAt,
    };
    byId.set(prevId, merged);
  };

  for (const r of existing) upsert(r);
  for (const r of incoming) upsert(r);

  return [...byId.values()]
    .sort((a, b) => {
      const qDiff = reviewQualityScore(b) - reviewQualityScore(a);
      if (qDiff !== 0) return qDiff;
      const aTime = a.createdAt ? Date.parse(a.createdAt) : 0;
      const bTime = b.createdAt ? Date.parse(b.createdAt) : 0;
      if (bTime !== aTime) return bTime - aTime;
      return a.id.localeCompare(b.id);
    })
    .slice(0, maxCount);
}

export function deriveTopRatingTags(
  reviews: StoredMovieReview[],
  maxTags = MAX_TAGS_PER_MOVIE,
): string[] {
  const counts = new Map<string, { label: string; weight: number }>();
  for (const review of reviews) {
    const weight = review.verifiedBuyer ? 2 : 1;
    for (const tag of review.tags) {
      const key = stripVietnamese(tag);
      if (!key) continue;
      const current = counts.get(key);
      if (!current) counts.set(key, { label: tag, weight });
      else current.weight += weight;
    }
  }
  return [...counts.values()]
    .sort((a, b) => b.weight - a.weight || a.label.localeCompare(b.label, "vi"))
    .slice(0, maxTags)
    .map((entry) => entry.label);
}

@Injectable()
export class ReviewsImportService {
  private readonly logger = new Logger(ReviewsImportService.name);

  constructor(
    private readonly momo: MomoReviewsService,
    private readonly prisma: PrismaService,
  ) {}

  async run() {
    const runId = randomUUID();
    const startedAt = new Date().toISOString();
    try {
      const snapshot = await this.momo.collect();
      const result = await this.importSnapshot(snapshot);
      const event = {
        job: "crawl-momo-reviews",
        runId,
        startedAt,
        finishedAt: new Date().toISOString(),
        status: snapshot.warnings.length ? "PARTIAL" : "SUCCESS",
        capturedAt: snapshot.capturedAt,
        sourceEntries: snapshot.entries.length,
        warnings: snapshot.warnings,
        ...result,
      };
      this.logger.log(JSON.stringify(event));
      return { event, snapshot };
    } catch (error) {
      this.logger.error(
        JSON.stringify({
          job: "crawl-momo-reviews",
          runId,
          startedAt,
          finishedAt: new Date().toISOString(),
          status: "FAILED",
          reason:
            error instanceof Error ? error.message : "MoMo reviews sync failed",
        }),
      );
      throw error;
    }
  }

  async importSnapshot(snapshot: MomoReviewsSnapshot) {
    const syncedAt = new Date(snapshot.capturedAt);
    return this.prisma.$transaction(
      async (tx) => {
        await tx.$queryRaw`SELECT 1 AS locked FROM pg_advisory_xact_lock(810710)`;
        const catalogMovies = await tx.movie.findMany({
          select: {
            id: true,
            title: true,
            originalTitle: true,
            genre: true,
            durationMinutes: true,
            releaseDate: true,
            ratingScore: true,
            ratingCount: true,
            verifiedRatingCount: true,
            ratingSource: true,
            ratingSourceUrl: true,
            ratingTags: true,
            reviewsJson: true,
          },
        });

        let matchedMovies = 0;
        let updatedMovies = 0;
        let unchangedMovies = 0;
        let totalReviewsStored = 0;

        for (const movie of catalogMovies) {
          const hit = matchCatalogMovie(movie, snapshot.entries);
          if (!hit) continue;
          matchedMovies++;

          const existingPayload = readStoredReviews(movie.reviewsJson);
          const mergedReviews = mergeReviews(
            existingPayload.reviews,
            hit.reviews,
          );
          const editorial = hit.editorial ?? existingPayload.editorial;
          const nextPayload: StoredReviewsPayload = {
            reviews: mergedReviews,
            editorial,
          };
          const nextTags = deriveTopRatingTags(mergedReviews);

          const existingScore = toNumericScore(movie.ratingScore);
          const nextScore = hit.ratingScore ?? existingScore;
          const nextCount =
            hit.ratingCount > 0 ? hit.ratingCount : (movie.ratingCount ?? 0);
          const nextVerified = Math.max(
            hit.verifiedRatingCount,
            movie.verifiedRatingCount ?? 0,
          );
          const nextSource =
            nextScore !== null || mergedReviews.length > 0
              ? snapshot.source
              : movie.ratingSource;
          const nextSourceUrl = hit.sourceUrl || movie.ratingSourceUrl;

          totalReviewsStored += mergedReviews.length;

          const changed =
            existingScore !== nextScore ||
            (movie.ratingCount ?? 0) !== nextCount ||
            (movie.verifiedRatingCount ?? 0) !== nextVerified ||
            movie.ratingSource !== nextSource ||
            movie.ratingSourceUrl !== nextSourceUrl ||
            JSON.stringify(movie.ratingTags ?? []) !==
              JSON.stringify(nextTags) ||
            JSON.stringify(existingPayload) !== JSON.stringify(nextPayload);

          if (!changed) {
            await tx.movie.update({
              where: { id: movie.id },
              data: { reviewsSyncedAt: syncedAt },
            });
            unchangedMovies++;
            continue;
          }

          await tx.movie.update({
            where: { id: movie.id },
            data: {
              ratingScore:
                nextScore !== null
                  ? new Prisma.Decimal(nextScore.toFixed(1))
                  : null,
              ratingCount: nextCount > 0 ? nextCount : null,
              verifiedRatingCount: nextVerified > 0 ? nextVerified : null,
              ratingSource: nextSource,
              ratingSourceUrl: nextSourceUrl,
              ratingTags: nextTags as Prisma.InputJsonValue,
              reviewsJson: nextPayload as unknown as Prisma.InputJsonValue,
              reviewsSyncedAt: syncedAt,
            },
          });
          updatedMovies++;
        }

        return {
          catalogMovies: catalogMovies.length,
          matchedMovies,
          updatedMovies,
          unchangedMovies,
          unmatchedCatalogCount: catalogMovies.length - matchedMovies,
          totalReviewsStored,
        };
      },
      { maxWait: 10000, timeout: 60000 },
    );
  }
}
