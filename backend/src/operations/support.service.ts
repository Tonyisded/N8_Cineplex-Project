import {
  ConflictException,
  ForbiddenException,
  Injectable,
  NotFoundException,
} from "@nestjs/common";
import { Interval } from "@nestjs/schedule";
import {
  Prisma,
  type SupportStatus,
  type SupportType,
  type User,
} from "../generated/prisma/client.js";
import { PrismaService } from "../prisma.service.js";
import type {
  CreateSupportDto,
  FoundItemDto,
  MessageDto,
  SupportActionDto,
} from "./dto.js";
import { missingOrder, orderInclude, orderView } from "./operations.service.js";

const closed = ["RESOLVED", "CLOSED"] satisfies SupportStatus[];
const financial = (type: SupportType) =>
  type === "REFUND" || type === "PAYMENT_NO_TICKET";
type TicketContext = {
  status: string;
  ticket: unknown;
  expiresAt: Date;
  showtime: { startAt: Date; endAt: Date };
  payments: { kind: string }[];
};

export function supportTypes(order: TicketContext, now: Date): SupportType[] {
  const types: SupportType[] = [];
  if (order.payments.some((p) => p.kind === "REFUND")) types.push("REFUND");
  if (!order.ticket && ["PENDING_PAYMENT", "EXPIRED"].includes(order.status))
    types.push("PAYMENT_NO_TICKET");
  if (order.status === "PAID" && order.ticket) types.push("TICKET_EMAIL");
  if (order.status === "PENDING_PAYMENT" && order.expiresAt > now)
    types.push("VOUCHER");
  if (order.status === "PAID" && order.ticket) {
    if (order.showtime.startAt > now) types.push("ACCESSIBILITY");
    if (order.showtime.endAt <= now)
      types.push("LOST_ITEM", "SERVICE_FEEDBACK");
  }
  return types;
}

const supportInclude = {
  order: { include: orderInclude },
  messages: {
    select: { id: true, authorRole: true, body: true, createdAt: true },
    orderBy: [{ createdAt: "asc" }, { id: "asc" }],
  },
} satisfies Prisma.SupportRequestInclude;
type Thread = Prisma.SupportRequestGetPayload<{
  include: typeof supportInclude;
}>;

function financialWorkComplete(
  request: { type: SupportType; paymentId: string | null },
  order: Thread["order"],
) {
  if (request.type === "REFUND") {
    return order.payments.some(
      (p) =>
        p.kind === "REFUND" &&
        p.operationState === "SUCCEEDED" &&
        (request.paymentId === null || p.id === request.paymentId),
    );
  }
  return (
    !!order.ticket ||
    (order.payments.some(
      (p) =>
        p.kind === "RECEIPT" &&
        p.status === "RESOLVED" &&
        (request.paymentId === null || p.id === request.paymentId),
    ) &&
      !order.payments.some(
        (p) => p.kind === "RECEIPT" && p.status === "NEEDS_ADMIN",
      ))
  );
}

@Injectable()
export class SupportService {
  constructor(private readonly db: PrismaService) {}

  private scope(user: User): Prisma.SupportRequestWhereInput {
    if (user.role === "CUSTOMER") return { order: { userId: user.id } };
    return { adminQueue: user.role === "ADMIN" };
  }

  private view(request: Thread, user: User) {
    return {
      id: request.id,
      type: request.type,
      status: request.status,
      seatCode: request.seatCode,
      assignedToMe: request.assigneeId === user.id,
      unassigned: !request.assigneeId,
      canResolve:
        !financial(request.type) ||
        (user.role === "ADMIN" &&
          financialWorkComplete(request, request.order)),
      paymentId: user.role === "ADMIN" ? request.paymentId : null,
      createdAt: request.createdAt,
      updatedAt: request.updatedAt,
      order: orderView(
        request.order,
        user.role === "ADMIN" ? "ADMIN" : "CUSTOMER",
      ),
      messages: request.messages,
    };
  }

  async eligibility(orderId: string, userId: string) {
    const order = await this.db.order.findFirst({
      where: { id: orderId, userId },
      include: orderInclude,
    });
    if (!order) throw missingOrder();
    return {
      items: supportTypes(order, new Date()),
      order: orderView(order, "CUSTOMER"),
    };
  }

  async list(user: User) {
    const items = await this.db.supportRequest.findMany({
      where: this.scope(user),
      orderBy: [{ updatedAt: "desc" }, { id: "desc" }],
      take: 100,
      select: {
        id: true,
        type: true,
        status: true,
        updatedAt: true,
        seatCode: true,
        order: {
          select: {
            ticket: { select: { bookingCode: true } },
            showtime: { select: { movie: { select: { title: true } } } },
          },
        },
      },
    });
    return {
      items: items.map(({ order, ...item }) => ({
        ...item,
        movie: order.showtime.movie.title,
        bookingCode: order.ticket?.bookingCode ?? null,
      })),
    };
  }

  async get(id: string, user: User) {
    const request = await this.db.supportRequest.findFirst({
      where: { id, ...this.scope(user) },
      include: supportInclude,
    });
    if (!request) throw new NotFoundException("Không tìm thấy yêu cầu.");
    return { item: this.view(request, user) };
  }

  private async lockOrder(tx: Prisma.TransactionClient, orderId: string) {
    await tx.$queryRaw`SELECT id FROM orders WHERE id = ${orderId}::uuid FOR UPDATE`;
  }

  private async lockRequest(
    tx: Prisma.TransactionClient,
    id: string,
    user: User,
  ) {
    await tx.$queryRaw`SELECT id FROM support_requests WHERE id = ${id}::uuid FOR UPDATE`;
    const request = await tx.supportRequest.findFirst({
      where: { id, ...this.scope(user) },
    });
    if (!request) throw new NotFoundException("Không tìm thấy yêu cầu.");
    return request;
  }

  async create(input: CreateSupportDto, user: User) {
    const { orderId, requestId, type, message } = input;
    await this.db.$transaction(async (tx) => {
      await this.lockOrder(tx, orderId);
      const order = await tx.order.findFirst({
        where: { id: orderId, userId: user.id },
        include: orderInclude,
      });
      if (!order) throw missingOrder();
      const previous = await tx.supportRequest.findUnique({
        where: { id: requestId },
        include: { messages: { where: { id: requestId } } },
      });
      if (previous) {
        if (
          previous.orderId === orderId &&
          previous.type === type &&
          previous.messages[0]?.body === message
        )
          return;
        throw new ConflictException(
          "Yêu cầu gửi lại khác với nội dung đã nhận.",
        );
      }
      if (!supportTypes(order, new Date()).includes(type))
        throw new ConflictException(
          "Loại yêu cầu không phù hợp với trạng thái của đơn.",
        );
      if (
        await tx.supportRequest.count({
          where: { orderId, type, status: { notIn: closed } },
        })
      )
        throw new ConflictException(
          "Đơn đã có một yêu cầu cùng loại đang mở. Hãy xem trong hộp hỗ trợ.",
        );
      const direct = type === "SERVICE_FEEDBACK";
      await tx.supportRequest.create({
        data: {
          id: requestId,
          orderId,
          type,
          adminQueue: direct,
          status: direct ? "ESCALATED" : "NEW",
          messages: {
            create: {
              id: requestId,
              body: message,
              authorId: user.id,
              authorRole: "CUSTOMER",
              ...(direct
                ? { notice: "ADMIN_NEW", nextAttemptAt: new Date() }
                : {}),
            },
          },
        },
      });
    });
    return this.get(requestId, user);
  }

  async showtimes() {
    const items = await this.db.showtime.findMany({
      where: {
        status: "ACTIVE",
        endAt: { lte: new Date() },
        orders: {
          some: { status: "PAID", seats: { some: { status: "ACTIVE" } } },
        },
      },
      orderBy: [{ endAt: "desc" }, { id: "desc" }],
      take: 100,
      select: {
        id: true,
        startAt: true,
        movie: { select: { title: true } },
        auditorium: { select: { name: true } },
      },
    });
    return {
      items: items.map((s) => ({
        id: s.id,
        startAt: s.startAt,
        movie: s.movie.title,
        auditorium: s.auditorium.name,
      })),
    };
  }

  async seats(showtimeId: string) {
    const seats = await this.db.orderSeat.findMany({
      where: {
        status: "ACTIVE",
        order: {
          showtimeId,
          status: "PAID",
          showtime: { status: "ACTIVE", endAt: { lte: new Date() } },
        },
      },
      select: { seatCode: true },
      distinct: ["seatCode"],
      orderBy: { seatCode: "asc" },
    });
    return { items: seats.map((s) => s.seatCode) };
  }

  async found(input: FoundItemDto, staff: User) {
    await this.db.$transaction(async (tx) => {
      await tx.$queryRaw`SELECT id FROM showtimes WHERE id = ${input.showtimeId}::uuid FOR UPDATE`;
      const seat = await tx.orderSeat.findFirst({
        where: {
          seatCode: input.seatCode,
          status: "ACTIVE",
          order: {
            status: "PAID",
            showtimeId: input.showtimeId,
            showtime: { status: "ACTIVE", endAt: { lte: new Date() } },
          },
        },
        select: { orderId: true },
      });
      if (!seat)
        throw new NotFoundException(
          "Ghế không có đơn hợp lệ trong suất đã kết thúc.",
        );
      await this.lockOrder(tx, seat.orderId);
      const existing = await tx.supportMessage.findUnique({
        where: { id: input.requestId },
        include: { request: true },
      });
      if (existing) {
        if (
          existing.authorId === staff.id &&
          existing.request.orderId === seat.orderId &&
          existing.body === input.message &&
          existing.notice === "FOUND_ITEM"
        )
          return;
        throw new ConflictException("Mã gửi lại đã dùng cho nội dung khác.");
      }
      const previous = await tx.supportRequest.findFirst({
        where: {
          orderId: seat.orderId,
          type: "LOST_ITEM",
          status: { notIn: closed },
        },
        orderBy: { createdAt: "desc" },
      });
      const message = {
        id: input.requestId,
        body: input.message,
        authorId: staff.id,
        authorRole: "STAFF" as const,
        notice: "FOUND_ITEM",
        nextAttemptAt: new Date(),
      };
      if (previous) {
        await tx.$queryRaw`SELECT id FROM support_requests WHERE id = ${previous.id}::uuid FOR UPDATE`;
        const current = await tx.supportRequest.findUniqueOrThrow({
          where: { id: previous.id },
        });
        if (closed.includes(current.status as (typeof closed)[number]))
          throw new ConflictException("Yêu cầu đã đóng. Hãy gửi lại báo cáo.");
        await tx.supportRequest.update({
          where: { id: current.id },
          data: {
            seatCode: input.seatCode,
            status: "WAITING_CUSTOMER",
            messages: { create: message },
          },
        });
      } else {
        await tx.supportRequest.create({
          data: {
            id: input.requestId,
            orderId: seat.orderId,
            seatCode: input.seatCode,
            type: "LOST_ITEM",
            status: "WAITING_CUSTOMER",
            assigneeId: staff.id,
            messages: { create: message },
          },
        });
      }
    });
    return { accepted: true };
  }

  async reply(id: string, input: MessageDto, user: User) {
    await this.db.$transaction(async (tx) => {
      const request = await this.lockRequest(tx, id, user);
      const replay = await tx.supportMessage.findUnique({
        where: { id: input.requestId },
      });
      if (replay) {
        if (
          replay.requestId === id &&
          replay.authorId === user.id &&
          replay.body === input.message
        )
          return;
        throw new ConflictException("Mã gửi lại đã dùng cho nội dung khác.");
      }
      if (closed.includes(request.status as (typeof closed)[number]))
        throw new ConflictException("Yêu cầu đã được giải quyết hoặc đóng.");
      if (user.role !== "CUSTOMER" && request.assigneeId !== user.id)
        throw new ForbiddenException("Hãy nhận yêu cầu trước khi trả lời.");
      await tx.supportRequest.update({
        where: { id },
        data: {
          status:
            user.role !== "CUSTOMER"
              ? "WAITING_CUSTOMER"
              : request.adminQueue
                ? "ESCALATED"
                : request.assigneeId
                  ? "ASSIGNED"
                  : "NEW",
          messages: {
            create: {
              id: input.requestId,
              body: input.message,
              authorId: user.id,
              authorRole: user.role,
              ...(user.role !== "CUSTOMER"
                ? { notice: "CUSTOMER_REPLY", nextAttemptAt: new Date() }
                : {}),
            },
          },
        },
      });
    });
    return this.get(id, user);
  }

  async action(id: string, input: SupportActionDto, user: User) {
    await this.db.$transaction(async (tx) => {
      const request = await this.lockRequest(tx, id, user);
      if (input.action === "CLOSE") {
        if (request.status === "CLOSED") return;
        if (
          request.status !== "RESOLVED" ||
          (user.role === "STAFF" && request.assigneeId !== user.id)
        )
          throw new ConflictException("Chỉ đóng yêu cầu đã giải quyết.");
        await tx.supportRequest.update({
          where: { id },
          data: { status: "CLOSED" },
        });
        return;
      }
      if (
        user.role === "CUSTOMER" ||
        closed.includes(request.status as (typeof closed)[number])
      )
        throw new ForbiddenException(
          "Không thể thực hiện thao tác trong trạng thái này.",
        );
      if (input.action === "CLAIM") {
        if (request.assigneeId === user.id) return;
        if (request.assigneeId)
          throw new ConflictException("Yêu cầu đã có người nhận.");
        await tx.supportRequest.update({
          where: { id },
          data: { assigneeId: user.id, status: "ASSIGNED" },
        });
        return;
      }
      if (request.assigneeId !== user.id)
        throw new ForbiddenException("Hãy nhận yêu cầu trước.");
      if (input.action === "ESCALATE") {
        if (user.role !== "STAFF" || !financial(request.type))
          throw new ForbiddenException(
            "Chỉ chuyển yêu cầu liên quan đến tiền.",
          );
        const matching = await tx.payment.findMany({
          where: {
            orderId: request.orderId,
            ...(request.type === "REFUND"
              ? { kind: "REFUND" }
              : { kind: "RECEIPT", issueReason: { not: null } }),
            status: { in: ["NEEDS_ADMIN", "PENDING"] },
          },
          select: { id: true },
          take: 2,
        });
        await tx.supportRequest.update({
          where: { id },
          data: {
            assigneeId: null,
            adminQueue: true,
            status: "ESCALATED",
            paymentId: matching.length === 1 ? matching[0].id : null,
            messages: {
              create: {
                body: "Yêu cầu đã được chuyển cho Admin.",
                authorId: user.id,
                authorRole: user.role,
                notice: "ADMIN_NEW",
                nextAttemptAt: new Date(),
              },
            },
          },
        });
        return;
      }
      if (financial(request.type)) {
        const order = await tx.order.findUniqueOrThrow({
          where: { id: request.orderId },
          include: orderInclude,
        });
        if (user.role !== "ADMIN" || !financialWorkComplete(request, order))
          throw new ConflictException(
            "Yêu cầu tài chính hoàn tất khi giao dịch liên quan đã xử lý.",
          );
      }
      await this.resolve(tx, id, "Yêu cầu đã được giải quyết.", user);
    });
    return { accepted: true };
  }

  private async resolve(
    tx: Prisma.TransactionClient,
    id: string,
    body: string,
    user?: User,
  ) {
    await tx.supportRequest.update({
      where: { id },
      data: {
        status: "RESOLVED",
        messages: {
          create: {
            body,
            authorId: user?.id,
            authorRole: user?.role,
            notice: "RESOLVED",
            nextAttemptAt: new Date(),
          },
        },
      },
    });
  }

  @Interval(15000)
  async resolvePayments() {
    const candidates = await this.db.$queryRaw<{ id: string }[]>`
      SELECT r.id FROM support_requests r
      JOIN orders o ON o.id = r.order_id
      WHERE r.status NOT IN ('RESOLVED', 'CLOSED') AND (
        (r.type = 'REFUND' AND EXISTS (
          SELECT 1 FROM payments p WHERE p.order_id = r.order_id AND p.kind = 'REFUND'
            AND p.operation_state = 'SUCCEEDED' AND p.paid_at >= r.created_at
            AND (r.payment_id IS NULL OR p.id = r.payment_id)
        )) OR (r.type = 'PAYMENT_NO_TICKET' AND (
          EXISTS (SELECT 1 FROM tickets t WHERE t.order_id = o.id)
          OR (r.admin_queue AND EXISTS (
            SELECT 1 FROM payments p WHERE p.order_id = r.order_id AND p.kind = 'RECEIPT'
              AND p.status = 'RESOLVED' AND (r.payment_id IS NULL OR p.id = r.payment_id)
          ) AND NOT EXISTS (
            SELECT 1 FROM payments p WHERE p.order_id = r.order_id AND p.kind = 'RECEIPT'
              AND p.status = 'NEEDS_ADMIN'
          ))
        ))
      ) ORDER BY r.created_at LIMIT 50
    `;
    for (const row of candidates) {
      await this.db.$transaction(async (tx) => {
        const locked = await tx.$queryRaw<{ id: string }[]>`
          SELECT id FROM support_requests WHERE id = ${row.id}::uuid
            AND status NOT IN ('RESOLVED', 'CLOSED') FOR UPDATE SKIP LOCKED
        `;
        if (locked.length)
          await this.resolve(
            tx,
            row.id,
            "Giao dịch liên quan đến đơn đã được xử lý.",
          );
      });
    }
  }
}
