import {
  BadRequestException,
  ConflictException,
  Injectable,
  NotFoundException,
} from "@nestjs/common";
import { ConfigService } from "@nestjs/config";
import { timingSafeEqual } from "node:crypto";
import { Prisma, type Role } from "../generated/prisma/client.js";
import { PrismaService } from "../prisma.service.js";
import { PaymentsService } from "../payments/payments.service.js";
import { ticketQrPayload, tokenHash } from "../payments/payment-domain.js";
import { NotificationsService } from "../notifications/notifications.service.js";

export const missingOrder = () =>
  new NotFoundException({
    code: "ORDER_NOT_FOUND",
    message: "Không tìm thấy đơn.",
  });
export const jsonRecord = (value: unknown): Record<string, unknown> =>
  value && typeof value === "object" && !Array.isArray(value)
    ? (value as Record<string, unknown>)
    : {};

export const orderInclude = {
  user: { select: { email: true } },
  showtime: {
    include: {
      movie: { select: { title: true } },
      auditorium: { select: { name: true } },
    },
  },
  seats: { orderBy: { seatCode: "asc" } },
  ticket: { include: { checkedInBy: { select: { fullName: true } } } },
  payments: { orderBy: { createdAt: "asc" } },
} satisfies Prisma.OrderInclude;
type OperationalOrder = Prisma.OrderGetPayload<{
  include: typeof orderInclude;
}>;

export function maskedEmail(email: string) {
  const [local, domain] = email.split("@");
  return domain ? local.slice(0, 1) + "***@" + domain : "***";
}

function comboLines(order: OperationalOrder) {
  const snapshot = jsonRecord(order.ticket?.snapshot);
  const source =
    Array.isArray(snapshot.comboItems) && snapshot.comboItems.length
      ? snapshot.comboItems
      : order.comboItems;
  if (Array.isArray(source) && source.length) {
    return source
      .map(jsonRecord)
      .filter(
        (item) =>
          typeof item.name === "string" &&
          Number.isInteger(item.quantity) &&
          Number(item.quantity) > 0,
      )
      .map((item) => ({
        name: String(item.name),
        quantity: Number(item.quantity),
      }));
  }
  return typeof snapshot.comboName === "string" && order.comboQuantity > 0
    ? [{ name: snapshot.comboName, quantity: order.comboQuantity }]
    : [];
}

export function orderView(order: OperationalOrder, role: Role) {
  const ticket = order.ticket;
  const payments = order.payments.map((p) => {
    const refund = jsonRecord(jsonRecord(p.snapshot).refundRetry);
    return {
      id: p.id,
      kind: p.kind,
      status: p.status,
      operationState: p.operationState,
      issueReason: p.issueReason,
      createdAt: p.createdAt,
      paidAt: p.paidAt,
      expectedAmount: p.expectedAmount.toString(),
      receivedAmount: p.receivedAmount?.toString() ?? null,
      attempts:
        p.kind === "REFUND" && typeof refund.sendAttempts === "number"
          ? refund.sendAttempts
          : undefined,
      refundAttempts:
        p.kind === "REFUND" && Array.isArray(refund.sendHistory)
          ? refund.sendHistory
              .map(jsonRecord)
              .filter(
                (attempt) =>
                  Number.isInteger(attempt.attempt) &&
                  typeof attempt.sentAt === "string" &&
                  [
                    "DISPATCHING",
                    "UNKNOWN",
                    "FAILED",
                    "NEEDS_REVIEW",
                    "PROCESSING",
                    "PENDING",
                    "CANCELLED",
                    "REVERSED",
                    "SUCCEEDED",
                  ].includes(String(attempt.status)),
              )
              .map((attempt) => ({
                attempt: attempt.attempt,
                sentAt: attempt.sentAt,
                status: attempt.status,
              }))
          : undefined,
      refundPhase: p.kind === "REFUND" ? refund.phase : undefined,
      ...(role === "ADMIN"
        ? {
            providerTransactionId: p.providerTransactionId,
            providerObjectId: p.providerObjectId,
            resolutionNote: p.resolutionNote,
            accountMasked:
              typeof jsonRecord(p.notificationState).recipientLabel === "string"
                ? (jsonRecord(p.notificationState).recipientLabel as string)
                : null,
            resumable:
              p.kind === "REFUND" &&
              p.operationState === "NEEDS_REVIEW" &&
              refund.version === 3 &&
              refund.phase === "WAITING_FUNDS" &&
              typeof refund.sendAttempts === "number" &&
              refund.sendAttempts < 4 &&
              !!p.providerObjectId &&
              (!p.leaseUntil || p.leaseUntil <= new Date()),
          }
        : {}),
    };
  });
  const timeline = [
    { kind: "ORDER", at: order.createdAt, status: order.status },
    ...payments
      .filter((p) => p.kind !== "REFUND")
      .map((p) => ({
        kind: p.kind,
        at: p.paidAt ?? p.createdAt,
        status: p.issueReason ?? p.operationState,
      })),
    ...(ticket
      ? [{ kind: "TICKET", at: ticket.issuedAt, status: ticket.status }]
      : []),
    ...(ticket?.emailSentAt
      ? [{ kind: "EMAIL", at: ticket.emailSentAt, status: "SENT" }]
      : []),
    ...payments
      .filter((p) => p.kind === "REFUND")
      .flatMap((p) => [
        { kind: "REFUND", at: p.createdAt, status: "REQUESTED" },
        ...(p.paidAt
          ? [{ kind: "REFUND", at: p.paidAt, status: p.operationState }]
          : []),
      ]),
  ].sort((a, b) => a.at.getTime() - b.at.getTime());
  return {
    id: order.id,
    bookingCode:
      ticket?.bookingCode ??
      order.payments.find((p) => p.kind === "INTENT")?.paymentCode ??
      order.id,
    ...(role === "CUSTOMER"
      ? {}
      : { emailMasked: maskedEmail(order.user.email) }),
    status: order.status,
    totalAmount: order.totalAmount.toString(),
    movie: order.showtime.movie.title,
    auditorium: order.showtime.auditorium.name,
    startAt: order.showtime.startAt,
    endAt: order.showtime.endAt,
    seats: order.seats.map((s) => ({ code: s.seatCode, status: s.status })),
    combos: comboLines(order),
    ticket: ticket
      ? {
          id: ticket.id,
          status: ticket.status,
          checkedInAt: ticket.checkedInAt,
          checkedInBy: ticket.checkedInBy?.fullName ?? null,
          emailSentCount: ticket.emailSentCount,
        }
      : null,
    payments,
    timeline,
  };
}

@Injectable()
export class OperationsService {
  constructor(
    private readonly db: PrismaService,
    private readonly config: ConfigService,
    private readonly payments: PaymentsService,
    private readonly notifications: NotificationsService,
  ) {}

  async search(q: string, role: Role) {
    const key = q.toLowerCase();
    const where: Prisma.OrderWhereInput = key.includes("@")
      ? { user: { email: key } }
      : {
          OR: [
            ...(/^[\da-f]{8}(?:-[\da-f]{4}){3}-[\da-f]{12}$/i.test(key)
              ? [{ id: key }]
              : []),
            { ticket: { bookingCode: q.toUpperCase() } },
            {
              payments: {
                some: { kind: "INTENT", paymentCode: q.toUpperCase() },
              },
            },
          ],
        };
    const rows = await this.db.order.findMany({
      where,
      include: orderInclude,
      orderBy: [{ createdAt: "desc" }, { id: "desc" }],
      take: 50,
    });
    return { items: rows.map((order) => orderView(order, role)) };
  }

  async check(id: string, role: Role) {
    const order = await this.db.order.findUnique({
      where: { id },
      select: {
        userId: true,
        payments: {
          where: { kind: "INTENT" },
          select: { providerObjectId: true },
        },
      },
    });
    if (!order) throw missingOrder();
    // A staff check only reconciles an existing payment link.
    if (order.payments[0]?.providerObjectId)
      await this.payments.check(id, order.userId, true);
    const current = await this.db.order.findUnique({
      where: { id },
      include: orderInclude,
    });
    if (!current) throw missingOrder();
    return { item: orderView(current, role) };
  }

  async resend(id: string) {
    const ticket = await this.db.ticket.findUnique({
      where: { orderId: id },
      select: { id: true },
    });
    if (!ticket) throw new NotFoundException("Đơn chưa có vé.");
    return this.notifications.resendTicket(ticket.id);
  }

  async scan(payload: string, staffId: string) {
    const parsed =
      /^N8T1:([\da-f]{8}(?:-[\da-f]{4}){3}-[\da-f]{12}):[\da-f]{64}$/.exec(
        payload,
      );
    if (
      !parsed ||
      !timingSafeEqual(
        Buffer.from(payload),
        Buffer.from(
          ticketQrPayload(
            parsed[1],
            this.config.getOrThrow<string>("TICKET_QR_SECRET"),
          ),
        ),
      )
    )
      throw new BadRequestException({
        code: "INVALID_QR",
        message: "QR vé không hợp lệ.",
      });
    const id = parsed[1],
      hash = tokenHash(payload);
    return this.db.$transaction(async (tx) => {
      const found = await tx.ticket.findUnique({
        where: { id, qrTokenHash: hash },
        select: {
          order: { select: { id: true, userId: true, showtimeId: true } },
        },
      });
      if (!found) throw new NotFoundException("Không tìm thấy vé.");
      const { order: ref } = found;
      // Match the payment/refund lock order so a scan cannot race the refund transition.
      await tx.$queryRaw(
        Prisma.sql`SELECT id FROM showtimes WHERE id = ${ref.showtimeId}::uuid FOR UPDATE`,
      );
      await tx.$queryRaw(
        Prisma.sql`SELECT id FROM users WHERE id = ${ref.userId}::uuid FOR UPDATE`,
      );
      await tx.$queryRaw(
        Prisma.sql`SELECT id FROM orders WHERE id = ${ref.id}::uuid FOR UPDATE`,
      );
      const order = await tx.order.findUniqueOrThrow({
        where: { id: ref.id },
        include: orderInclude,
      });
      const [clock] = await tx.$queryRaw<
        { now: Date }[]
      >`SELECT clock_timestamp() AS now`;
      const now = clock.now;
      if (order.ticket?.checkedInAt || order.ticket?.status === "USED")
        throw new ConflictException({
          code: "ALREADY_CHECKED_IN",
          message: "Vé đã được check-in. Không giao combo lần nữa.",
        });
      const from = order.showtime.startAt.getTime() - 90 * 60_000;
      if (
        !order.ticket ||
        order.ticket.status !== "VALID" ||
        order.status !== "PAID" ||
        order.showtime.status !== "ACTIVE" ||
        now.getTime() < from ||
        now >= order.ticket.expiresAt
      )
        throw new ConflictException({
          code: "CHECK_IN_UNAVAILABLE",
          message: "Vé chưa đến giờ check-in hoặc đã hết hiệu lực.",
        });
      const combos = comboLines(order);
      const changed = await tx.ticket.updateMany({
        where: {
          id,
          qrTokenHash: hash,
          status: "VALID",
          checkedInAt: null,
          comboRedeemedAt: null,
        },
        data: {
          status: "USED",
          checkedInAt: now,
          checkedInById: staffId,
          comboRedeemedAt: combos.length ? now : null,
        },
      });
      if (!changed.count)
        throw new ConflictException("Vé đã thay đổi. Hãy kiểm tra lại.");
      await tx.$queryRaw(
        Prisma.sql`SELECT id FROM users WHERE id = ${staffId}::uuid FOR SHARE`,
      );
      const actor = await tx.user.findFirst({
        where: { id: staffId, role: "STAFF", isActive: true },
        select: { fullName: true },
      });
      if (!actor)
        throw new ConflictException("Tài khoản Staff không còn hoạt động.");
      return {
        item: {
          bookingCode: order.ticket.bookingCode,
          movie: order.showtime.movie.title,
          seats: order.seats
            .filter((s) => s.status === "ACTIVE")
            .map((s) => s.seatCode),
          combos,
          checkedInAt: now,
          checkedInBy: actor.fullName,
        },
      };
    });
  }
}
