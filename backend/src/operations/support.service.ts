import {
  ConflictException,
  ForbiddenException,
  Injectable,
  NotFoundException,
  Optional,
  type OnModuleDestroy,
  type OnModuleInit,
} from "@nestjs/common";
import { Interval } from "@nestjs/schedule";
import {
  Prisma,
  type Role,
  type SupportStatus,
  type SupportType,
  type User,
} from "../generated/prisma/client.js";
import { PrismaService } from "../prisma.service.js";
import { PaymentLifecycleEvents } from "../payments/payment-events.js";
import type {
  CreateSupportDto,
  FoundItemDto,
  MessageDto,
  SupportActionDto,
} from "./dto.js";
import {
  OperationsService,
  missingOrder,
  orderInclude,
  orderView,
} from "./operations.service.js";
import {
  isFinancialSupportType,
  supportScopeForRole,
} from "./support-scope.js";
import {
  SupportGateway,
  type SupportBroadcastTarget,
  type SupportSocketMessagePayload,
} from "./support.gateway.js";
import { SupportNotifications } from "./support-notifications.js";

const closed = ["RESOLVED", "CLOSED"] satisfies SupportStatus[];
const financial = isFinancialSupportType;
export const REFUND_SUPPORT_DELAY_MS = 60_000;

type TicketContext = {
  status: string;
  ticket: unknown;
  expiresAt: Date;
  showtime: { startAt: Date; endAt: Date };
  payments: { kind: string; operationState?: string; createdAt?: Date }[];
};

export function supportTypes(order: TicketContext, now: Date): SupportType[] {
  const types: SupportType[] = [];
  if (
    order.payments.some(
      (p) =>
        p.kind === "REFUND" &&
        p.operationState !== "SUCCEEDED" &&
        p.createdAt instanceof Date &&
        now.getTime() - p.createdAt.getTime() >= REFUND_SUPPORT_DELAY_MS,
    )
  )
    types.push("REFUND");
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
    select: {
      id: true,
      authorRole: true,
      isInternal: true,
      body: true,
      createdAt: true,
    },
    orderBy: [{ createdAt: "asc" }, { id: "asc" }],
  },
} satisfies Prisma.SupportRequestInclude;
type Thread = Prisma.SupportRequestGetPayload<{
  include: typeof supportInclude;
}>;

type BroadcastEvent = {
  target: SupportBroadcastTarget;
  message?: SupportSocketMessagePayload;
  reason?: string;
  deliverNow?: boolean;
};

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
export class SupportService implements OnModuleInit, OnModuleDestroy {
  private unsubscribeEvents?: () => void;

  constructor(
    private readonly db: PrismaService,
    @Optional() private readonly gateway?: SupportGateway,
    @Optional() private readonly operations?: OperationsService,
    @Optional() private readonly notifications?: SupportNotifications,
    @Optional() private readonly events?: PaymentLifecycleEvents,
  ) {}

  onModuleInit() {
    this.unsubscribeEvents = this.events?.onOrderFinancialSettled((orderId) => {
      void this.resolvePaymentsForOrder(orderId).catch(() => {});
    });
  }

  onModuleDestroy() {
    this.unsubscribeEvents?.();
  }

  private scope(user: User): Prisma.SupportRequestWhereInput {
    return supportScopeForRole(user.id, user.role);
  }

  private emit(event?: BroadcastEvent | null) {
    if (!event) return;
    if (event.message) {
      this.gateway?.publishMessage(event.target, event.message);
    }
    if (event.reason) {
      this.gateway?.publishUpdate(event.target, event.reason);
    }
    if (event.deliverNow) {
      void this.notifications?.deliver().catch(() => {});
    }
  }

  private toSocketMessage(message: {
    id: string;
    authorRole: Role | null;
    isInternal: boolean;
    body: string;
    createdAt: Date;
  }): SupportSocketMessagePayload {
    return {
      id: message.id,
      authorRole: message.authorRole,
      isInternal: message.isInternal,
      body: message.body,
      createdAt: message.createdAt.toISOString(),
    };
  }

  private view(request: Thread, user: User) {
    const isOpen = !closed.includes(request.status as (typeof closed)[number]);
    const assignedToMe = request.assigneeId === user.id;
    const isMoney = financial(request.type);
    const messages =
      user.role === "CUSTOMER"
        ? request.messages.filter((m) => !m.isInternal)
        : request.messages;
    const canClaim =
      isOpen &&
      !request.assigneeId &&
      ((user.role === "STAFF" && !request.adminQueue) ||
        (user.role === "ADMIN" && request.adminQueue));
    const canChatCustomer =
      isOpen &&
      (user.role === "CUSTOMER" ||
        (user.role === "STAFF" && !request.adminQueue && assignedToMe) ||
        (user.role === "ADMIN" && request.adminQueue && assignedToMe));
    const canChatInternal = isOpen && user.role !== "CUSTOMER" && isMoney;
    const canResolve =
      isOpen &&
      (isMoney
        ? user.role === "ADMIN" &&
          request.adminQueue &&
          assignedToMe &&
          financialWorkComplete(request, request.order)
        : (user.role === "STAFF" && !request.adminQueue && assignedToMe) ||
          (user.role === "ADMIN" && request.adminQueue && assignedToMe));
    const canClose =
      request.status !== "CLOSED" &&
      (user.role === "CUSTOMER" ||
        (request.status === "RESOLVED" &&
          (user.role === "ADMIN" || (!request.adminQueue && assignedToMe))));
    const canEscalate =
      isOpen &&
      user.role === "STAFF" &&
      !request.adminQueue &&
      assignedToMe &&
      isMoney;
    const canReturnToStaff =
      isOpen && user.role === "ADMIN" && request.adminQueue && isMoney;
    const canResendTicket =
      isOpen &&
      request.type === "TICKET_EMAIL" &&
      ["VALID", "USED"].includes(request.order.ticket?.status ?? "") &&
      ((user.role === "STAFF" && !request.adminQueue && assignedToMe) ||
        user.role === "ADMIN");
    const canCheckPayment =
      isOpen &&
      request.type === "PAYMENT_NO_TICKET" &&
      request.order.payments.some((p) => p.kind === "INTENT") &&
      ((user.role === "STAFF" && !request.adminQueue && assignedToMe) ||
        user.role === "ADMIN");

    return {
      id: request.id,
      type: request.type,
      status: request.status,
      adminQueue: request.adminQueue,
      seatCode: request.seatCode,
      assignedToMe,
      unassigned: !request.assigneeId,
      canClaim,
      canChatCustomer,
      canChatInternal,
      canEscalate,
      canReturnToStaff,
      canResendTicket,
      canCheckPayment,
      canResolve,
      canClose,
      paymentId: user.role === "ADMIN" ? request.paymentId : null,
      createdAt: request.createdAt,
      updatedAt: request.updatedAt,
      order: orderView(
        request.order,
        user.role === "ADMIN" ? "ADMIN" : "CUSTOMER",
      ),
      messages,
    };
  }

  async supportOrders(userId: string) {
    const now = new Date();
    const recentCutoff = new Date(now.getTime() - 14 * 86_400_000);
    const orders = await this.db.order.findMany({
      where: {
        userId,
        OR: [
          {
            status: {
              in: ["PENDING_PAYMENT", "PAID", "REFUND_PENDING", "REFUNDED"],
            },
          },
          {
            status: "EXPIRED",
            createdAt: { gte: recentCutoff },
            OR: [{ payments: { some: {} } }, { supportRequests: { some: {} } }],
          },
        ],
      },
      include: {
        showtime: {
          include: {
            movie: { select: { title: true } },
            auditorium: { select: { name: true } },
          },
        },
        seats: { orderBy: { seatCode: "asc" } },
        ticket: { select: { id: true, bookingCode: true, status: true } },
        payments: {
          orderBy: { createdAt: "asc" },
          select: {
            id: true,
            kind: true,
            status: true,
            operationState: true,
            paymentCode: true,
            createdAt: true,
          },
        },
        supportRequests: {
          where: { status: { notIn: closed } },
          orderBy: [{ updatedAt: "desc" }],
          select: { id: true, type: true, status: true, seatCode: true },
        },
      },
      orderBy: [{ createdAt: "desc" }, { id: "desc" }],
      take: 50,
    });

    const items = orders
      .map((order) => {
        const eligibleTypes = supportTypes(order, now);
        const refund = order.payments.find((p) => p.kind === "REFUND");
        return {
          id: order.id,
          bookingCode:
            order.ticket?.bookingCode ??
            order.payments.find((p) => p.kind === "INTENT")?.paymentCode ??
            order.id,
          status: order.status,
          movie: order.showtime.movie.title,
          auditorium: order.showtime.auditorium.name,
          startAt: order.showtime.startAt,
          endAt: order.showtime.endAt,
          expiresAt: order.expiresAt,
          totalAmount: order.totalAmount.toString(),
          seats: order.seats.map((s) => s.seatCode),
          hasPaymentIntent: order.payments.some((p) => p.kind === "INTENT"),
          refundCreatedAt: refund?.createdAt ?? null,
          refundState: refund?.operationState ?? null,
          eligibleTypes,
          openRequests: order.supportRequests,
        };
      })
      .filter(
        (item) => item.eligibleTypes.length > 0 || item.openRequests.length > 0,
      );

    return { serverTime: now.toISOString(), items };
  }

  async eligibility(orderId: string, userId: string) {
    const order = await this.db.order.findFirst({
      where: { id: orderId, userId },
      include: orderInclude,
    });
    if (!order) throw missingOrder();
    const openRequests = await this.db.supportRequest.findMany({
      where: { orderId, status: { notIn: closed } },
      select: { id: true, type: true, status: true, seatCode: true },
    });
    return {
      items: supportTypes(order, new Date()),
      openRequests,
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
        orderId: true,
        type: true,
        status: true,
        adminQueue: true,
        assigneeId: true,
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
      items: items.map(({ order, assigneeId, ...item }) => ({
        ...item,
        assignedToMe: assigneeId === user.id,
        unassigned: !assigneeId,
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
      include: { order: { select: { userId: true } } },
    });
    if (!request) throw new NotFoundException("Không tìm thấy yêu cầu.");
    return request;
  }

  async create(input: CreateSupportDto, user: User) {
    const { orderId, requestId, type, message } = input;
    const event = await this.db.$transaction<BroadcastEvent | null>(
      async (tx) => {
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
            return null;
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
        const created = await tx.supportRequest.create({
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
                isInternal: false,
                notice: direct ? "ADMIN_NEW" : "STAFF_NEW",
                nextAttemptAt: new Date(),
              },
            },
          },
          include: {
            messages: { where: { id: requestId } },
          },
        });
        const firstMessage = created.messages[0];
        return {
          target: {
            requestId: created.id,
            ownerUserId: order.userId,
            type: created.type,
            status: created.status,
            adminQueue: created.adminQueue,
            assigneeId: created.assigneeId,
            updatedAt: created.updatedAt.toISOString(),
          },
          message: firstMessage
            ? this.toSocketMessage(firstMessage)
            : undefined,
          reason: "CREATED",
          deliverNow: true,
        };
      },
    );
    this.emit(event);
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
    const event = await this.db.$transaction<BroadcastEvent | null>(
      async (tx) => {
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
          select: { orderId: true, order: { select: { userId: true } } },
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
            return null;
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
          isInternal: false,
          notice: "FOUND_ITEM",
          nextAttemptAt: new Date(),
        };
        if (previous) {
          await tx.$queryRaw`SELECT id FROM support_requests WHERE id = ${previous.id}::uuid FOR UPDATE`;
          const current = await tx.supportRequest.findUniqueOrThrow({
            where: { id: previous.id },
          });
          if (closed.includes(current.status as (typeof closed)[number]))
            throw new ConflictException(
              "Yêu cầu đã đóng. Hãy gửi lại báo cáo.",
            );
          const updated = await tx.supportRequest.update({
            where: { id: current.id },
            data: {
              seatCode: input.seatCode,
              status: "WAITING_CUSTOMER",
              messages: { create: message },
            },
            include: { messages: { where: { id: input.requestId } } },
          });
          return {
            target: {
              requestId: updated.id,
              ownerUserId: seat.order.userId,
              type: updated.type,
              status: updated.status,
              adminQueue: updated.adminQueue,
              assigneeId: updated.assigneeId,
              updatedAt: updated.updatedAt.toISOString(),
            },
            message: updated.messages[0]
              ? this.toSocketMessage(updated.messages[0])
              : undefined,
            reason: "FOUND_ITEM",
            deliverNow: true,
          };
        }
        const created = await tx.supportRequest.create({
          data: {
            id: input.requestId,
            orderId: seat.orderId,
            seatCode: input.seatCode,
            type: "LOST_ITEM",
            status: "WAITING_CUSTOMER",
            assigneeId: staff.id,
            messages: { create: message },
          },
          include: { messages: { where: { id: input.requestId } } },
        });
        return {
          target: {
            requestId: created.id,
            ownerUserId: seat.order.userId,
            type: created.type,
            status: created.status,
            adminQueue: created.adminQueue,
            assigneeId: created.assigneeId,
            updatedAt: created.updatedAt.toISOString(),
          },
          message: created.messages[0]
            ? this.toSocketMessage(created.messages[0])
            : undefined,
          reason: "FOUND_ITEM",
          deliverNow: true,
        };
      },
    );
    this.emit(event);
    return { accepted: true };
  }

  async reply(id: string, input: MessageDto, user: User) {
    const isInternal = input.isInternal === true;
    const event = await this.db.$transaction<BroadcastEvent | null>(
      async (tx) => {
        const request = await this.lockRequest(tx, id, user);
        const replay = await tx.supportMessage.findUnique({
          where: { id: input.requestId },
        });
        if (replay) {
          if (
            replay.requestId === id &&
            replay.authorId === user.id &&
            replay.body === input.message &&
            replay.isInternal === isInternal
          )
            return null;
          throw new ConflictException("Mã gửi lại đã dùng cho nội dung khác.");
        }
        if (closed.includes(request.status as (typeof closed)[number]))
          throw new ConflictException("Yêu cầu đã được giải quyết hoặc đóng.");

        if (isInternal) {
          if (user.role === "CUSTOMER")
            throw new ForbiddenException("Không có quyền gửi tin nhắn nội bộ.");
          if (!financial(request.type))
            throw new ForbiddenException(
              "Chỉ dùng trao đổi nội bộ cho yêu cầu thanh toán hoặc hoàn tiền.",
            );
          const updated = await tx.supportRequest.update({
            where: { id },
            data: {
              messages: {
                create: {
                  id: input.requestId,
                  body: input.message,
                  authorId: user.id,
                  authorRole: user.role,
                  isInternal: true,
                  notice:
                    user.role === "STAFF" ? "INTERNAL_ADMIN" : "INTERNAL_STAFF",
                  nextAttemptAt: new Date(),
                },
              },
            },
            include: { messages: { where: { id: input.requestId } } },
          });
          return {
            target: {
              requestId: updated.id,
              ownerUserId: request.order.userId,
              type: updated.type,
              status: updated.status,
              adminQueue: updated.adminQueue,
              assigneeId: updated.assigneeId,
              updatedAt: updated.updatedAt.toISOString(),
            },
            message: updated.messages[0]
              ? this.toSocketMessage(updated.messages[0])
              : undefined,
            deliverNow: true,
          };
        }

        if (user.role === "STAFF") {
          if (request.adminQueue)
            throw new ForbiddenException(
              "Yêu cầu đang ở hàng đợi Admin. Hãy dùng kênh trao đổi nội bộ hoặc chờ Admin trả lại.",
            );
          if (request.assigneeId !== user.id)
            throw new ForbiddenException("Hãy nhận yêu cầu trước khi trả lời.");
        } else if (user.role === "ADMIN") {
          if (!request.adminQueue || request.assigneeId !== user.id)
            throw new ForbiddenException("Hãy nhận yêu cầu trước khi trả lời.");
        }

        const updated = await tx.supportRequest.update({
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
                isInternal: false,
                ...(user.role !== "CUSTOMER"
                  ? { notice: "CUSTOMER_REPLY", nextAttemptAt: new Date() }
                  : {}),
              },
            },
          },
          include: { messages: { where: { id: input.requestId } } },
        });
        return {
          target: {
            requestId: updated.id,
            ownerUserId: request.order.userId,
            type: updated.type,
            status: updated.status,
            adminQueue: updated.adminQueue,
            assigneeId: updated.assigneeId,
            updatedAt: updated.updatedAt.toISOString(),
          },
          message: updated.messages[0]
            ? this.toSocketMessage(updated.messages[0])
            : undefined,
          deliverNow: user.role !== "CUSTOMER",
        };
      },
    );
    this.emit(event);
    return this.get(id, user);
  }

  async action(id: string, input: SupportActionDto, user: User) {
    const event = await this.db.$transaction<BroadcastEvent | null>(
      async (tx) => {
        const request = await this.lockRequest(tx, id, user);
        if (input.action === "CLOSE") {
          if (request.status === "CLOSED") return null;
          if (user.role !== "CUSTOMER") {
            if (
              request.status !== "RESOLVED" ||
              (user.role === "STAFF" &&
                (request.adminQueue || request.assigneeId !== user.id))
            )
              throw new ConflictException("Chỉ đóng yêu cầu đã giải quyết.");
          }
          const body =
            user.role === "CUSTOMER"
              ? "Khách hàng đã đóng yêu cầu."
              : "Yêu cầu đã được đóng.";
          const updated = await tx.supportRequest.update({
            where: { id },
            data: {
              status: "CLOSED",
              messages: {
                create: {
                  body,
                  authorId: user.id,
                  authorRole: user.role,
                  isInternal: false,
                },
              },
            },
            include: {
              messages: { orderBy: [{ createdAt: "desc" }], take: 1 },
            },
          });
          return {
            target: {
              requestId: updated.id,
              ownerUserId: request.order.userId,
              type: updated.type,
              status: updated.status,
              adminQueue: updated.adminQueue,
              assigneeId: updated.assigneeId,
              updatedAt: updated.updatedAt.toISOString(),
            },
            message: updated.messages[0]
              ? this.toSocketMessage(updated.messages[0])
              : undefined,
            reason: "CLOSED",
          };
        }
        if (
          user.role === "CUSTOMER" ||
          closed.includes(request.status as (typeof closed)[number])
        )
          throw new ForbiddenException(
            "Không thể thực hiện thao tác trong trạng thái này.",
          );

        if (input.action === "RETURN_TO_STAFF") {
          if (
            user.role !== "ADMIN" ||
            !request.adminQueue ||
            !financial(request.type)
          )
            throw new ForbiddenException(
              "Chỉ Admin mới có thể trả yêu cầu tài chính về cho Staff.",
            );
          const updated = await tx.supportRequest.update({
            where: { id },
            data: {
              adminQueue: false,
              assigneeId: null,
              status: "NEW",
              messages: {
                create: {
                  body: "Admin đã trả yêu cầu về cho Staff tiếp tục trao đổi với khách.",
                  authorId: user.id,
                  authorRole: "ADMIN",
                  isInternal: true,
                  notice: "INTERNAL_STAFF",
                  nextAttemptAt: new Date(),
                },
              },
            },
            include: {
              messages: { orderBy: [{ createdAt: "desc" }], take: 1 },
            },
          });
          return {
            target: {
              requestId: updated.id,
              ownerUserId: request.order.userId,
              type: updated.type,
              status: updated.status,
              adminQueue: updated.adminQueue,
              assigneeId: updated.assigneeId,
              updatedAt: updated.updatedAt.toISOString(),
            },
            message: updated.messages[0]
              ? this.toSocketMessage(updated.messages[0])
              : undefined,
            reason: "RETURNED_TO_STAFF",
            deliverNow: true,
          };
        }

        if (input.action === "CLAIM") {
          if (
            (user.role === "STAFF" && request.adminQueue) ||
            (user.role === "ADMIN" && !request.adminQueue)
          )
            throw new ForbiddenException(
              "Yêu cầu hiện không thuộc hàng đợi của bạn.",
            );
          if (request.assigneeId === user.id) return null;
          if (request.assigneeId)
            throw new ConflictException("Yêu cầu đã có người nhận.");
          const updated = await tx.supportRequest.update({
            where: { id },
            data: { assigneeId: user.id, status: "ASSIGNED" },
          });
          return {
            target: {
              requestId: updated.id,
              ownerUserId: request.order.userId,
              type: updated.type,
              status: updated.status,
              adminQueue: updated.adminQueue,
              assigneeId: updated.assigneeId,
              updatedAt: updated.updatedAt.toISOString(),
            },
            reason: "CLAIMED",
          };
        }
        if (request.assigneeId !== user.id)
          throw new ForbiddenException("Hãy nhận yêu cầu trước.");
        if (input.action === "ESCALATE") {
          if (
            user.role !== "STAFF" ||
            request.adminQueue ||
            !financial(request.type)
          )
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
          const updated = await tx.supportRequest.update({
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
                  isInternal: false,
                  notice: "ADMIN_NEW",
                  nextAttemptAt: new Date(),
                },
              },
            },
            include: {
              messages: { orderBy: [{ createdAt: "desc" }], take: 1 },
            },
          });
          return {
            target: {
              requestId: updated.id,
              ownerUserId: request.order.userId,
              type: updated.type,
              status: updated.status,
              adminQueue: updated.adminQueue,
              assigneeId: updated.assigneeId,
              updatedAt: updated.updatedAt.toISOString(),
            },
            message: updated.messages[0]
              ? this.toSocketMessage(updated.messages[0])
              : undefined,
            reason: "ESCALATED",
            deliverNow: true,
          };
        }
        if (financial(request.type)) {
          const order = await tx.order.findUniqueOrThrow({
            where: { id: request.orderId },
            include: orderInclude,
          });
          if (
            user.role !== "ADMIN" ||
            !request.adminQueue ||
            !financialWorkComplete(request, order)
          )
            throw new ConflictException(
              "Yêu cầu tài chính hoàn tất khi giao dịch liên quan đã xử lý.",
            );
        } else if (
          (user.role === "STAFF" && request.adminQueue) ||
          (user.role === "ADMIN" && !request.adminQueue)
        ) {
          throw new ForbiddenException(
            "Yêu cầu hiện không thuộc hàng đợi của bạn.",
          );
        }
        return this.resolve(
          tx,
          id,
          request.order.userId,
          "Yêu cầu đã được giải quyết.",
          user,
        );
      },
    );
    this.emit(event);
    return { accepted: true };
  }

  async resendTicket(id: string, user: User) {
    if (!this.operations)
      throw new ConflictException("Chức năng gửi lại email vé chưa sẵn sàng.");
    const request = await this.db.supportRequest.findFirst({
      where: { id, ...this.scope(user) },
      include: { order: { select: { userId: true } } },
    });
    if (!request) throw new NotFoundException("Không tìm thấy yêu cầu.");
    if (request.type !== "TICKET_EMAIL")
      throw new ConflictException(
        "Thao tác gửi lại email chỉ áp dụng cho yêu cầu email vé.",
      );
    if (closed.includes(request.status as (typeof closed)[number]))
      throw new ConflictException("Yêu cầu đã được giải quyết hoặc đóng.");
    if (
      user.role === "STAFF" &&
      (request.adminQueue || request.assigneeId !== user.id)
    )
      throw new ForbiddenException("Hãy nhận yêu cầu trước khi gửi lại vé.");

    await this.operations.resend(request.orderId);
    const ticket = await this.db.ticket.findUnique({
      where: { orderId: request.orderId },
      select: { emailSentCount: true },
    });
    const emailSentCount = ticket?.emailSentCount ?? 1;
    const event = await this.db.$transaction<BroadcastEvent | null>(
      async (tx) => {
        const locked = await this.lockRequest(tx, id, user);
        if (closed.includes(locked.status as (typeof closed)[number]))
          return null;
        return this.resolve(
          tx,
          id,
          locked.order.userId,
          `Nhân viên đã gửi lại email vé tới địa chỉ đã xác minh (lần ${emailSentCount}) — Thành công.`,
          user,
        );
      },
    );
    this.emit(event);
    const thread = await this.get(id, user);
    return { sent: true, emailSentCount, item: thread.item };
  }

  async resolveEmailTicketsForOrder(orderId: string, actor?: User) {
    const openTickets = await this.db.supportRequest.findMany({
      where: {
        orderId,
        type: "TICKET_EMAIL",
        status: { notIn: closed },
      },
      include: { order: { select: { userId: true } } },
    });
    if (!openTickets.length) return;
    const ticket = await this.db.ticket.findUnique({
      where: { orderId },
      select: { emailSentCount: true },
    });
    const emailSentCount = ticket?.emailSentCount ?? 1;
    for (const row of openTickets) {
      const event = await this.db.$transaction<BroadcastEvent | null>(
        async (tx) => {
          const locked = await tx.$queryRaw<{ id: string }[]>`
            SELECT id FROM support_requests WHERE id = ${row.id}::uuid
              AND status NOT IN ('RESOLVED', 'CLOSED') FOR UPDATE SKIP LOCKED
          `;
          if (!locked.length) return null;
          return this.resolve(
            tx,
            row.id,
            row.order.userId,
            `Nhân viên đã gửi lại email vé tới địa chỉ đã xác minh (lần ${emailSentCount}) — Thành công.`,
            actor,
          );
        },
      );
      this.emit(event);
    }
  }

  async checkPayment(id: string, user: User) {
    if (!this.operations)
      throw new ConflictException(
        "Chức năng kiểm tra thanh toán chưa sẵn sàng.",
      );
    if (user.role === "CUSTOMER")
      throw new ForbiddenException("Không có quyền đối soát thanh toán.");
    const request = await this.db.supportRequest.findFirst({
      where: { id, ...this.scope(user) },
      include: { order: { select: { userId: true } } },
    });
    if (!request) throw new NotFoundException("Không tìm thấy yêu cầu.");
    if (request.type !== "PAYMENT_NO_TICKET")
      throw new ConflictException(
        "Chỉ kiểm tra thanh toán cho yêu cầu chưa có vé.",
      );
    if (closed.includes(request.status as (typeof closed)[number]))
      throw new ConflictException("Yêu cầu đã được giải quyết hoặc đóng.");
    if (
      user.role === "STAFF" &&
      (request.adminQueue || request.assigneeId !== user.id)
    )
      throw new ForbiddenException(
        "Hãy nhận yêu cầu trước khi kiểm tra thanh toán.",
      );

    await this.operations.check(request.orderId, user.role);
    await this.resolvePaymentsForOrder(request.orderId);
    const thread = await this.get(id, user);
    const ticketIssued = !!thread.item.order.ticket;
    const needsAdmin = thread.item.order.payments.some(
      (p) => p.kind === "RECEIPT" && p.status === "NEEDS_ADMIN",
    );
    const summary = ticketIssued
      ? "Đã xác nhận thanh toán và phát vé — yêu cầu tự động chuyển Đã giải quyết."
      : needsAdmin
        ? "PayOS ghi nhận giao dịch bất thường (sai số tiền / thanh toán trễ) — cần Admin đối soát."
        : "Đã kiểm tra PayOS: chưa ghi nhận giao dịch thanh toán thành công cho đơn này.";
    return {
      paid: ticketIssued,
      ticketIssued,
      summary,
      item: thread.item,
    };
  }

  private async resolve(
    tx: Prisma.TransactionClient,
    id: string,
    ownerUserId: string,
    body: string,
    user?: User,
  ): Promise<BroadcastEvent> {
    const updated = await tx.supportRequest.update({
      where: { id },
      data: {
        status: "RESOLVED",
        messages: {
          create: {
            body,
            authorId: user?.id,
            authorRole: user?.role,
            isInternal: false,
            notice: "RESOLVED",
            nextAttemptAt: new Date(),
          },
        },
      },
      include: {
        messages: { orderBy: [{ createdAt: "desc" }], take: 1 },
      },
    });
    return {
      target: {
        requestId: updated.id,
        ownerUserId,
        type: updated.type,
        status: updated.status,
        adminQueue: updated.adminQueue,
        assigneeId: updated.assigneeId,
        updatedAt: updated.updatedAt.toISOString(),
      },
      message: updated.messages[0]
        ? this.toSocketMessage(updated.messages[0])
        : undefined,
      reason: "RESOLVED",
      deliverNow: true,
    };
  }

  async resolvePaymentsForOrder(orderId: string) {
    const candidates = await this.db.$queryRaw<
      { id: string; user_id: string }[]
    >`
      SELECT r.id, o.user_id FROM support_requests r
      JOIN orders o ON o.id = r.order_id
      WHERE r.order_id = ${orderId}::uuid
        AND r.status NOT IN ('RESOLVED', 'CLOSED') AND (
        (r.type = 'REFUND' AND EXISTS (
          SELECT 1 FROM payments p WHERE p.order_id = r.order_id AND p.kind = 'REFUND'
            AND p.operation_state = 'SUCCEEDED'
            AND (r.payment_id IS NULL OR p.id = r.payment_id)
        )) OR (r.type = 'PAYMENT_NO_TICKET' AND (
          EXISTS (SELECT 1 FROM tickets t WHERE t.order_id = o.id)
          OR (EXISTS (
            SELECT 1 FROM payments p WHERE p.order_id = r.order_id AND p.kind = 'RECEIPT'
              AND p.status = 'RESOLVED' AND (r.payment_id IS NULL OR p.id = r.payment_id)
          ) AND NOT EXISTS (
            SELECT 1 FROM payments p WHERE p.order_id = r.order_id AND p.kind = 'RECEIPT'
              AND p.status = 'NEEDS_ADMIN'
          ))
        ))
      ) ORDER BY r.created_at LIMIT 20
    `;
    for (const row of candidates) {
      const event = await this.db.$transaction<BroadcastEvent | null>(
        async (tx) => {
          const locked = await tx.$queryRaw<{ id: string }[]>`
            SELECT id FROM support_requests WHERE id = ${row.id}::uuid
              AND status NOT IN ('RESOLVED', 'CLOSED') FOR UPDATE SKIP LOCKED
          `;
          if (!locked.length) return null;
          return this.resolve(
            tx,
            row.id,
            row.user_id,
            "Giao dịch liên quan đến đơn đã được xử lý thành công.",
          );
        },
      );
      this.emit(event);
    }
  }

  @Interval(15000)
  async resolvePayments() {
    const candidates = await this.db.$queryRaw<
      { id: string; user_id: string }[]
    >`
      SELECT r.id, o.user_id FROM support_requests r
      JOIN orders o ON o.id = r.order_id
      WHERE r.status NOT IN ('RESOLVED', 'CLOSED') AND (
        (r.type = 'REFUND' AND EXISTS (
          SELECT 1 FROM payments p WHERE p.order_id = r.order_id AND p.kind = 'REFUND'
            AND p.operation_state = 'SUCCEEDED'
            AND (r.payment_id IS NULL OR p.id = r.payment_id)
        )) OR (r.type = 'PAYMENT_NO_TICKET' AND (
          EXISTS (SELECT 1 FROM tickets t WHERE t.order_id = o.id)
          OR (EXISTS (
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
      const event = await this.db.$transaction<BroadcastEvent | null>(
        async (tx) => {
          const locked = await tx.$queryRaw<{ id: string }[]>`
            SELECT id FROM support_requests WHERE id = ${row.id}::uuid
              AND status NOT IN ('RESOLVED', 'CLOSED') FOR UPDATE SKIP LOCKED
          `;
          if (!locked.length) return null;
          return this.resolve(
            tx,
            row.id,
            row.user_id,
            "Giao dịch liên quan đến đơn đã được xử lý thành công.",
          );
        },
      );
      this.emit(event);
    }
  }
}
