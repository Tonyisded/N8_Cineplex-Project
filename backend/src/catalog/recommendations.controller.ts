import { Controller, Get, Header, Req, UseGuards } from "@nestjs/common";
import {
  ApiBearerAuth,
  ApiOkResponse,
  ApiOperation,
  ApiTags,
} from "@nestjs/swagger";
import {
  JwtGuard,
  RoleGuard,
  Roles,
  type AuthRequest,
} from "../auth/guards.js";
import { businessDate } from "../crawler/normalize.js";
import { PrismaService } from "../prisma.service.js";
import type { DiscoverAvailability, DiscoverMovieInput } from "./discover.js";
import { buildPersonalizedRecommendations } from "./recommendations.js";

@ApiTags("Movies")
@ApiBearerAuth()
@UseGuards(JwtGuard, RoleGuard)
@Roles("CUSTOMER")
@Controller("me/recommendations")
export class RecommendationsController {
  constructor(private readonly prisma: PrismaService) {}

  @Get()
  @Header("Cache-Control", "private, no-store")
  @ApiOperation({
    summary:
      "Personalized now-showing movie recommendations based on the signed-in customer's paid booking history",
  })
  @ApiOkResponse({
    description:
      "Returns eligible=false when the customer has no paid tickets at N8 Cineplex; otherwise returns a single curated list of up to 5 hot unwatched now-showing movies drawn silently from up to 2 favorite genres.",
  })
  async get(@Req() req: AuthRequest) {
    const now = new Date();
    const today = businessDate(now);

    const paidOrders = await this.prisma.order.findMany({
      where: {
        userId: req.user.id,
        status: "PAID",
        ticket: {
          status: { in: ["VALID", "USED", "EXPIRED"] },
        },
      },
      orderBy: [{ createdAt: "desc" }],
      take: 200,
      select: {
        createdAt: true,
        showtime: {
          select: {
            movieId: true,
            movie: {
              select: { genre: true },
            },
          },
        },
      },
    });

    if (!paidOrders.length) {
      return {
        businessDate: today,
        serverTime: now.toISOString(),
        eligible: false,
        totalWatchedMovies: 0,
        movies: [],
      };
    }

    const history = paidOrders.map((order) => ({
      movieId: order.showtime.movieId,
      genre: order.showtime.movie.genre,
      purchasedAt: order.createdAt,
    }));

    const heatCutoff = new Date(now.getTime() - 14 * 86_400_000);
    const [movieRows, heatRows] = await Promise.all([
      this.prisma.movie.findMany({
        where: {
          showtimes: {
            some: { status: "ACTIVE", startAt: { gt: now } },
          },
        },
        include: {
          showtimes: {
            where: { status: "ACTIVE", startAt: { gt: now } },
            orderBy: [{ startAt: "asc" }],
            select: { startAt: true },
          },
        },
      }),
      this.prisma.$queryRaw<{ movie_id: string; sold_seats: number }[]>`
        SELECT s.movie_id, COUNT(os.id)::int AS sold_seats
        FROM order_seats os
        JOIN orders o ON o.id = os.order_id
        JOIN showtimes s ON s.id = o.showtime_id
        WHERE o.status = 'PAID'
          AND os.status = 'ACTIVE'
          AND o.created_at >= ${heatCutoff}
        GROUP BY s.movie_id
      `,
    ]);

    const soldSeatsByMovieId = new Map<string, number>(
      heatRows.map((row) => [row.movie_id, Number(row.sold_seats) || 0]),
    );

    const inputs: DiscoverMovieInput[] = movieRows.map(
      ({ showtimes, ...movie }) => {
        const releaseIso =
          movie.releaseDate?.toISOString().slice(0, 10) ?? null;
        const nextShowtimeAt = showtimes[0]?.startAt ?? null;
        const isComingSoon =
          releaseIso !== null &&
          releaseIso > today &&
          (!nextShowtimeAt || nextShowtimeAt >= movie.releaseDate!);
        const availability: DiscoverAvailability =
          showtimes.length > 0 && !isComingSoon
            ? "NOW_SHOWING"
            : isComingSoon
              ? "COMING_SOON"
              : "ARCHIVE";
        return {
          ...movie,
          availability,
          upcomingShowtimeCount: showtimes.length,
          nextShowtimeAt,
        };
      },
    );

    const result = buildPersonalizedRecommendations(history, inputs, {
      now,
      user: req.user,
      soldSeatsByMovieId,
    });

    return {
      businessDate: today,
      serverTime: now.toISOString(),
      ...result,
    };
  }
}
