import { Injectable } from "@nestjs/common";

export const MOMO_MOVIES_URL = "https://www.momo.vn/cinema/phim-chieu";
export const MOMO_REVIEWS_URL = "https://www.momo.vn/cinema/review";

const ALLOWED_MOMO_HOSTS = new Set(["www.momo.vn", "momo.vn"]);
const MAX_RESPONSE_BYTES = 4 * 1024 * 1024;
const FETCH_TIMEOUT_MS = 15_000;
const USER_AGENT =
  "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

export type StoredMovieReview = {
  id: string;
  author: string;
  score: number | null;
  content: string;
  tags: string[];
  verifiedBuyer: boolean;
  likes: number;
  createdAt: string | null;
  source: "MOMO";
};

export type EditorialReviewSummary = {
  title: string;
  summary: string;
  publishedAt: string | null;
  source: "MOMO";
};

export type StoredReviewsPayload = {
  reviews: StoredMovieReview[];
  editorial: EditorialReviewSummary | null;
};

export type MomoMovieEntry = {
  externalId: string;
  title: string;
  originalTitle: string | null;
  sourceUrl: string;
  releaseDate: string | null;
  durationMinutes: number | null;
  genres: string[];
  ratingScore: number | null;
  ratingCount: number;
  verifiedRatingCount: number;
  reviews: StoredMovieReview[];
  editorial: EditorialReviewSummary | null;
};

export type MomoReviewsSnapshot = {
  capturedAt: string;
  source: "MOMO";
  entries: MomoMovieEntry[];
  warnings: string[];
};

export function sanitizeText(value: unknown, maxLength: number): string {
  if (typeof value !== "string") return "";
  const stripped = value
    .replace(/<[^>]*>/g, " ")
    .replace(/\b(?:https?:\/\/|www\.)\S+/gi, " ")
    .replace(/[\u0000-\u001F\u007F]+/g, " ")
    .replace(/\s+/g, " ")
    .trim();
  if (!stripped) return "";
  return stripped.length > maxLength
    ? `${stripped.slice(0, Math.max(1, maxLength - 1)).trimEnd()}…`
    : stripped;
}

export function parseVietnamTimestamp(value: unknown): string | null {
  if (typeof value !== "string") return null;
  const trimmed = value.trim();
  if (!trimmed) return null;
  const localMatch =
    /^(\d{4})-(\d{2})-(\d{2})[ T](\d{2}):(\d{2}):(\d{2})$/.exec(trimmed);
  if (localMatch) {
    const iso = `${localMatch[1]}-${localMatch[2]}-${localMatch[3]}T${localMatch[4]}:${localMatch[5]}:${localMatch[6]}+07:00`;
    const date = new Date(iso);
    return Number.isFinite(date.getTime()) ? date.toISOString() : null;
  }
  const parsed = new Date(trimmed);
  return Number.isFinite(parsed.getTime()) ? parsed.toISOString() : null;
}

function parseOpeningDate(value: unknown): string | null {
  if (typeof value !== "string") return null;
  const match = /^(\d{4}-\d{2}-\d{2})/.exec(value.trim());
  if (!match) return null;
  const date = new Date(`${match[1]}T00:00:00Z`);
  return Number.isFinite(date.getTime()) &&
    date.toISOString().slice(0, 10) === match[1]
    ? match[1]
    : null;
}

function parseScore(value: unknown): number | null {
  const num = typeof value === "number" ? value : Number(value);
  if (!Number.isFinite(num) || num <= 0 || num > 10) return null;
  return Math.round(num * 10) / 10;
}

function parseNonNegativeInt(value: unknown): number {
  const num = typeof value === "number" ? value : Number(value);
  if (!Number.isFinite(num) || num < 0) return 0;
  return Math.floor(num);
}

function normalizeMomoMovieUrl(raw: unknown): string | null {
  if (typeof raw !== "string" || !raw.trim()) return null;
  try {
    const url = new URL(raw.trim(), "https://www.momo.vn");
    if (
      url.protocol !== "https:" ||
      !ALLOWED_MOMO_HOSTS.has(url.hostname) ||
      url.username ||
      url.password ||
      (url.port && url.port !== "443") ||
      !url.pathname.startsWith("/cinema/")
    ) {
      return null;
    }
    return `https://www.momo.vn${url.pathname.replace(/\/+$/, "")}`;
  } catch {
    return null;
  }
}

export function extractNextData(html: string): Record<string, unknown> {
  const match =
    /<script\s+id=["']__NEXT_DATA__["'][^>]*>([\s\S]*?)<\/script>/i.exec(html);
  if (!match) {
    throw new Error("MoMo page does not contain __NEXT_DATA__ payload");
  }
  const parsed = JSON.parse(match[1]) as {
    props?: { pageProps?: Record<string, unknown> };
  };
  const pageProps = parsed?.props?.pageProps;
  if (!pageProps || typeof pageProps !== "object") {
    throw new Error("MoMo __NEXT_DATA__ missing props.pageProps");
  }
  return pageProps;
}

export function parseMomoReviewComment(raw: unknown): StoredMovieReview | null {
  if (!raw || typeof raw !== "object") return null;
  const record = raw as Record<string, unknown>;
  const content = sanitizeText(record.desc, 500);
  const rawTags = Array.isArray(record.tagsV2) ? record.tagsV2 : [];
  const tags: string[] = [];
  const seenTags = new Set<string>();
  for (const tag of rawTags) {
    if (!tag || typeof tag !== "object") continue;
    const keyword = sanitizeText((tag as Record<string, unknown>).keyword, 40);
    const lower = keyword.toLowerCase();
    if (keyword && !seenTags.has(lower)) {
      seenTags.add(lower);
      tags.push(keyword);
      if (tags.length >= 6) break;
    }
  }
  if (!content && tags.length === 0) return null;
  const author = sanitizeText(record.creatorName, 80) || "Khán giả MoMo";
  const postId =
    record.postId !== undefined && record.postId !== null
      ? String(record.postId).replace(/[^0-9A-Za-z_-]/g, "")
      : "";
  const createdAt = parseVietnamTimestamp(
    record.createdTime ?? record.updatedTime,
  );
  const id = postId
    ? `momo-${postId}`
    : `momo-${Buffer.from(`${author}|${content.slice(0, 60)}`)
        .toString("base64url")
        .slice(0, 24)}`;
  return {
    id,
    author,
    score: parseScore(record.point),
    content: content || tags.join(" · "),
    tags,
    verifiedBuyer: record.paid === true,
    likes: parseNonNegativeInt(record.likeCount),
    createdAt,
    source: "MOMO",
  };
}

function readDataItems(bucket: unknown): Record<string, unknown>[] {
  if (!bucket || typeof bucket !== "object") return [];
  const data = (bucket as Record<string, unknown>).Data;
  if (Array.isArray(data)) {
    return data.filter(
      (item): item is Record<string, unknown> =>
        Boolean(item) && typeof item === "object",
    );
  }
  if (data && typeof data === "object") {
    const items =
      (data as Record<string, unknown>).Items ??
      (data as Record<string, unknown>).List;
    if (Array.isArray(items)) {
      return items.filter(
        (item): item is Record<string, unknown> =>
          Boolean(item) && typeof item === "object",
      );
    }
  }
  return [];
}

function extractGenres(item: Record<string, unknown>): string[] {
  const genres: string[] = [];
  const seen = new Set<string>();
  const add = (raw: unknown) => {
    const cleaned = sanitizeText(raw, 40);
    const key = cleaned.toLowerCase();
    if (cleaned && !seen.has(key)) {
      seen.add(key);
      genres.push(cleaned);
    }
  };
  if (Array.isArray(item.Projects)) {
    for (const project of item.Projects) {
      if (project && typeof project === "object") {
        add((project as Record<string, unknown>).Name);
      }
    }
  }
  if (typeof item.ApiGenreName === "string") {
    for (const part of item.ApiGenreName.split(/[,·|/]/)) add(part);
  }
  return genres;
}

function parseEditorialByFilmId(
  pageProps: Record<string, unknown>,
): Map<string, EditorialReviewSummary> {
  const map = new Map<string, EditorialReviewSummary>();
  const list = pageProps.publishedReviews;
  if (!Array.isArray(list)) return map;
  for (const raw of list) {
    if (!raw || typeof raw !== "object") continue;
    const item = raw as Record<string, unknown>;
    const filmId =
      item.film_id !== undefined && item.film_id !== null
        ? String(item.film_id)
        : "";
    const title = sanitizeText(item.title, 180);
    const summary = sanitizeText(item.summary, 420);
    if (!filmId || (!title && !summary)) continue;
    map.set(filmId, {
      title: title || "Góc nhìn MoMo Cinema",
      summary: summary || title,
      publishedAt: parseVietnamTimestamp(item.published_at ?? item.created_at),
      source: "MOMO",
    });
  }
  return map;
}

export function parseMomoPageProps(
  pagePropsList: Record<string, unknown>[],
): MomoMovieEntry[] {
  const byId = new Map<string, MomoMovieEntry>();
  const editorials = new Map<string, EditorialReviewSummary>();

  for (const pageProps of pagePropsList) {
    for (const [filmId, summary] of parseEditorialByFilmId(pageProps)) {
      if (!editorials.has(filmId)) editorials.set(filmId, summary);
    }
  }

  const buckets = [
    "dataMoviesNow",
    "dataMoviesSoon",
    "dataMoviesOTT",
    "dataCineplexComments",
  ];

  for (const pageProps of pagePropsList) {
    for (const bucketName of buckets) {
      for (const item of readDataItems(pageProps[bucketName])) {
        const rawId = item.Id ?? item.ApiFilmId;
        const externalId =
          rawId !== undefined && rawId !== null ? String(rawId).trim() : "";
        const title = sanitizeText(item.Title, 200);
        if (!externalId || !title) continue;

        const originalTitle = sanitizeText(item.TitleEn, 200) || null;
        const sourceUrl =
          normalizeMomoMovieUrl(item.Link ?? item.Url) ??
          `https://www.momo.vn/cinema/film-${externalId}`;
        const meta =
          item.Meta && typeof item.Meta === "object"
            ? (item.Meta as Record<string, unknown>)
            : null;
        const ratingCount = Math.max(
          parseNonNegativeInt(item.ApiRatingTotal),
          parseNonNegativeInt(meta?.RatingCount),
        );
        const rawScore =
          parseScore(item.ApiRatingPoint) ?? parseScore(meta?.RatingValue);
        const ratingScore = ratingCount > 0 ? rawScore : null;
        const verifiedRatingCount = parseNonNegativeInt(item.ApiTotalPaid);
        const durationRaw = parseNonNegativeInt(item.Duration);
        const durationMinutes =
          durationRaw >= 20 && durationRaw <= 600 ? durationRaw : null;
        const releaseDate = parseOpeningDate(item.OpeningDate);
        const genres = extractGenres(item);
        const topComments = Array.isArray(item.TopComments)
          ? item.TopComments.map(parseMomoReviewComment).filter(
              (c): c is StoredMovieReview => c !== null,
            )
          : [];

        const existing = byId.get(externalId);
        if (!existing) {
          byId.set(externalId, {
            externalId,
            title,
            originalTitle:
              originalTitle && originalTitle !== title ? originalTitle : null,
            sourceUrl,
            releaseDate,
            durationMinutes,
            genres,
            ratingScore,
            ratingCount,
            verifiedRatingCount,
            reviews: topComments,
            editorial: editorials.get(externalId) ?? null,
          });
        } else {
          if (ratingCount > existing.ratingCount && ratingScore !== null) {
            existing.ratingScore = ratingScore;
            existing.ratingCount = ratingCount;
          } else if (existing.ratingScore === null && ratingScore !== null) {
            existing.ratingScore = ratingScore;
            existing.ratingCount = Math.max(existing.ratingCount, ratingCount);
          }
          existing.verifiedRatingCount = Math.max(
            existing.verifiedRatingCount,
            verifiedRatingCount,
          );
          if (
            !existing.originalTitle &&
            originalTitle &&
            originalTitle !== title
          )
            existing.originalTitle = originalTitle;
          if (!existing.releaseDate && releaseDate)
            existing.releaseDate = releaseDate;
          if (!existing.durationMinutes && durationMinutes)
            existing.durationMinutes = durationMinutes;
          if (
            existing.sourceUrl.includes("/cinema/film-") &&
            !sourceUrl.includes("/cinema/film-")
          )
            existing.sourceUrl = sourceUrl;
          for (const g of genres) {
            if (
              !existing.genres.some((x) => x.toLowerCase() === g.toLowerCase())
            )
              existing.genres.push(g);
          }
          for (const comment of topComments) {
            if (!existing.reviews.some((c) => c.id === comment.id)) {
              existing.reviews.push(comment);
            }
          }
          if (!existing.editorial) {
            existing.editorial = editorials.get(externalId) ?? null;
          }
        }
      }
    }
  }

  return [...byId.values()];
}

@Injectable()
export class MomoReviewsService {
  async collect(): Promise<MomoReviewsSnapshot> {
    const warnings: string[] = [];
    const pagePropsList: Record<string, unknown>[] = [];
    const urls = [MOMO_MOVIES_URL, MOMO_REVIEWS_URL];

    for (const url of urls) {
      try {
        const html = await this.fetchAllowedHtml(url);
        pagePropsList.push(extractNextData(html));
      } catch (error) {
        warnings.push(
          `${url}: ${error instanceof Error ? error.message : "fetch failed"}`,
        );
      }
    }

    if (pagePropsList.length === 0) {
      throw new Error(
        `MoMo Cinema fetch failed for all sources: ${warnings.join("; ")}`,
      );
    }

    return {
      capturedAt: new Date().toISOString(),
      source: "MOMO",
      entries: parseMomoPageProps(pagePropsList),
      warnings,
    };
  }

  private async fetchAllowedHtml(targetUrl: string): Promise<string> {
    let current = this.validateMomoUrl(targetUrl);
    for (let hop = 0; hop <= 1; hop++) {
      const controller = new AbortController();
      const timer = setTimeout(() => controller.abort(), FETCH_TIMEOUT_MS);
      try {
        const response = await fetch(current, {
          method: "GET",
          redirect: "manual",
          signal: controller.signal,
          headers: {
            "User-Agent": USER_AGENT,
            Accept: "text/html,application/xhtml+xml",
            "Accept-Language": "vi-VN,vi;q=0.9,en;q=0.5",
          },
        });
        if (response.status >= 300 && response.status < 400) {
          const location = response.headers.get("location");
          if (!location || hop === 1) {
            throw new Error(`Unexpected redirect (${response.status})`);
          }
          current = this.validateMomoUrl(new URL(location, current).href);
          continue;
        }
        if (response.status !== 200) {
          throw new Error(`HTTP ${response.status}`);
        }
        const buffer = Buffer.from(await response.arrayBuffer());
        if (buffer.byteLength > MAX_RESPONSE_BYTES) {
          throw new Error("Response exceeded maximum allowed size");
        }
        return buffer.toString("utf8");
      } finally {
        clearTimeout(timer);
      }
    }
    throw new Error("Exceeded redirect limit");
  }

  private validateMomoUrl(raw: string): string {
    const url = new URL(raw);
    if (
      url.protocol !== "https:" ||
      !ALLOWED_MOMO_HOSTS.has(url.hostname) ||
      url.username ||
      url.password ||
      (url.port && url.port !== "443") ||
      !url.pathname.startsWith("/cinema")
    ) {
      throw new Error(`Disallowed MoMo URL: ${raw}`);
    }
    return url.href;
  }
}
