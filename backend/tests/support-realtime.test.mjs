import test from "node:test";
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import { Test } from "@nestjs/testing";
import { io } from "socket.io-client";
import { AuthService } from "../dist/auth/auth.service.js";
import { PrismaService } from "../dist/prisma.service.js";
import { BookingGateway } from "../dist/booking/booking.gateway.js";
import { PaymentLifecycleEvents } from "../dist/payments/payment-events.js";
import { SupportGateway } from "../dist/operations/support.gateway.js";
import { SupportService } from "../dist/operations/support.service.js";
import { supportScopeForRole } from "../dist/operations/support-scope.js";

function makeJwt(sub) {
  const header = Buffer.from(
    JSON.stringify({ alg: "HS256", typ: "JWT" }),
  ).toString("base64url");
  const payload = Buffer.from(
    JSON.stringify({
      sub,
      exp: Math.floor(Date.now() / 1000) + 3600,
    }),
  ).toString("base64url");
  return `${header}.${payload}.sig`;
}

function makeOrder(orderId, userId, overrides = {}) {
  return {
    id: orderId,
    userId,
    status: "PAID",
    totalAmount: { toString: () => "100000" },
    comboItems: [],
    comboQuantity: 0,
    createdAt: new Date("2026-12-08T09:00:00Z"),
    expiresAt: new Date("2026-12-08T09:15:00Z"),
    user: { email: "customer@example.invalid" },
    showtime: {
      startAt: new Date("2026-12-08T12:00:00Z"),
      endAt: new Date("2026-12-08T14:00:00Z"),
      movie: { title: "Phim thử nghiệm" },
      auditorium: { name: "Phòng 1" },
    },
    seats: [{ seatCode: "A1", status: "ACTIVE" }],
    ticket: {
      id: randomUUID(),
      bookingCode: "N8TEST001",
      status: "VALID",
      issuedAt: new Date("2026-12-08T09:05:00Z"),
      checkedInAt: null,
      checkedInBy: null,
      emailSentAt: new Date("2026-12-08T09:05:10Z"),
      emailSentCount: 1,
      snapshot: {},
    },
    payments: [],
    ...overrides,
  };
}

function makeMockDb(initialRequest) {
  const state = {
    request: {
      ...initialRequest,
      messages: [...initialRequest.messages],
    },
  };
  const tx = {
    $queryRaw: async () => [{ id: state.request.id }],
    supportRequest: {
      findFirst: async () => ({
        ...state.request,
        order: { userId: state.request.order.userId },
      }),
      update: async ({ data }) => {
        if (data.status !== undefined) state.request.status = data.status;
        if (data.adminQueue !== undefined)
          state.request.adminQueue = data.adminQueue;
        if (data.assigneeId !== undefined)
          state.request.assigneeId = data.assigneeId;
        if (data.paymentId !== undefined)
          state.request.paymentId = data.paymentId;
        state.request.updatedAt = new Date();
        const created = data.messages?.create;
        if (created) {
          const msg = {
            id: created.id ?? randomUUID(),
            requestId: state.request.id,
            authorId: created.authorId ?? null,
            authorRole: created.authorRole ?? null,
            isInternal: created.isInternal === true,
            body: created.body,
            notice: created.notice ?? null,
            createdAt: new Date(),
          };
          state.request.messages.push(msg);
          return {
            ...state.request,
            messages: [msg],
          };
        }
        return { ...state.request, messages: [] };
      },
    },
    supportMessage: {
      findUnique: async ({ where }) =>
        state.request.messages.find((m) => m.id === where.id) ?? null,
    },
    payment: {
      findMany: async () => [],
    },
    order: {
      findUniqueOrThrow: async () => state.request.order,
    },
  };
  return {
    state,
    db: {
      $transaction: async (cb) => cb(tx),
      $queryRaw: async () => [],
      supportRequest: {
        findFirst: async ({ where }) => {
          if (where.id && where.id !== state.request.id) return null;
          if (
            where.order?.userId &&
            where.order.userId !== state.request.order.userId
          )
            return null;
          if (where.type?.not && where.type.not === state.request.type)
            return null;
          return {
            ...state.request,
            messages: [...state.request.messages],
          };
        },
        findMany: async () => [state.request],
      },
      ticket: {
        findUnique: async () => state.request.order.ticket,
      },
    },
  };
}

test("supportScopeForRole keeps SERVICE_FEEDBACK hidden from Staff while sharing financial tickets with Staff and Admin", () => {
  const customerId = randomUUID();
  assert.deepEqual(supportScopeForRole(customerId, "CUSTOMER"), {
    order: { userId: customerId },
  });
  assert.deepEqual(supportScopeForRole(randomUUID(), "STAFF"), {
    type: { not: "SERVICE_FEEDBACK" },
  });
  assert.deepEqual(supportScopeForRole(randomUUID(), "ADMIN"), {
    OR: [
      { adminQueue: true },
      { type: { in: ["REFUND", "PAYMENT_NO_TICKET"] } },
    ],
  });
});

test("customer can close an open ticket early and internal messages never leak to customers", async () => {
  const customer = { id: randomUUID(), role: "CUSTOMER" };
  const staff = { id: randomUUID(), role: "STAFF" };
  const admin = { id: randomUUID(), role: "ADMIN" };
  const reqId = randomUUID();
  const order = makeOrder(randomUUID(), customer.id, {
    status: "PENDING_PAYMENT",
    ticket: null,
    payments: [
      {
        id: randomUUID(),
        kind: "INTENT",
        status: "PENDING",
        operationState: "PROCESSING",
        issueReason: null,
        createdAt: new Date("2026-12-08T09:00:00Z"),
        paidAt: null,
        expectedAmount: { toString: () => "100000" },
        receivedAmount: null,
        snapshot: {},
        notificationState: {},
      },
    ],
  });
  const { db, state } = makeMockDb({
    id: reqId,
    orderId: order.id,
    assigneeId: staff.id,
    paymentId: null,
    seatCode: null,
    type: "PAYMENT_NO_TICKET",
    status: "ESCALATED",
    adminQueue: true,
    createdAt: new Date("2026-12-08T09:05:00Z"),
    updatedAt: new Date("2026-12-08T09:05:00Z"),
    order,
    messages: [
      {
        id: randomUUID(),
        requestId: reqId,
        authorId: customer.id,
        authorRole: "CUSTOMER",
        isInternal: false,
        body: "Tôi đã chuyển khoản nhưng chưa thấy vé",
        createdAt: new Date("2026-12-08T09:05:00Z"),
      },
    ],
  });
  const broadcasts = [];
  const gateway = {
    publishMessage: (target, message) =>
      broadcasts.push({ kind: "MSG", target, message }),
    publishUpdate: (target, reason) =>
      broadcasts.push({ kind: "UPD", target, reason }),
  };
  const service = new SupportService(db, gateway);

  // Customer cannot send internal message.
  await assert.rejects(
    service.reply(
      reqId,
      { requestId: randomUUID(), message: "lén", isInternal: true },
      customer,
    ),
    (err) => err.getStatus() === 403,
  );

  // Admin sends internal note to Staff -> Staff sees it, Customer does NOT.
  await service.reply(
    reqId,
    {
      requestId: randomUUID(),
      message: "Đơn này trên PayOS chưa có giao dịch chuyển tiền",
      isInternal: true,
    },
    admin,
  );
  const staffView = (await service.get(reqId, staff)).item;
  const customerView = (await service.get(reqId, customer)).item;
  assert.equal(staffView.messages.length, 2);
  assert.equal(staffView.messages[1].isInternal, true);
  assert.equal(customerView.messages.length, 1);
  assert.equal(customerView.canClose, true);

  // Admin returns ticket to Staff -> adminQueue becomes false, internal note recorded.
  await service.action(reqId, { action: "RETURN_TO_STAFF" }, admin);
  assert.equal(state.request.adminQueue, false);
  assert.equal(state.request.status, "NEW");
  assert.equal((await service.get(reqId, customer)).item.messages.length, 1);

  // Customer closes ticket early (while status is NEW, before RESOLVED).
  await service.action(reqId, { action: "CLOSE" }, customer);
  assert.equal(state.request.status, "CLOSED");
  assert.ok(broadcasts.some((b) => b.kind === "UPD" && b.reason === "CLOSED"));
  const closedView = (await service.get(reqId, customer)).item;
  assert.equal(closedView.canClose, false);
  assert.ok(
    closedView.messages.some((m) =>
      m.body.includes("Khách hàng đã đóng yêu cầu"),
    ),
  );
});

test("TICKET_EMAIL resendTicket auto-resolves on success and stays open with error on failure", async () => {
  const customer = { id: randomUUID(), role: "CUSTOMER" };
  const staff = { id: randomUUID(), role: "STAFF" };
  const reqId = randomUUID();
  const order = makeOrder(randomUUID(), customer.id);
  const { db, state } = makeMockDb({
    id: reqId,
    orderId: order.id,
    assigneeId: staff.id,
    paymentId: null,
    seatCode: null,
    type: "TICKET_EMAIL",
    status: "ASSIGNED",
    adminQueue: false,
    createdAt: new Date("2026-12-08T09:10:00Z"),
    updatedAt: new Date("2026-12-08T09:10:00Z"),
    order,
    messages: [],
  });

  let shouldFail = true;
  let delivered = 0;
  const broadcasts = [];
  const service = new SupportService(
    db,
    {
      publishMessage: (t, m) => broadcasts.push({ kind: "MSG", t, m }),
      publishUpdate: (t, r) => broadcasts.push({ kind: "UPD", t, r }),
    },
    {
      resend: async () => {
        if (shouldFail) {
          const err = new Error("Chưa gửi được email. Hãy thử lại.");
          err.getStatus = () => 503;
          throw err;
        }
        state.request.order.ticket.emailSentCount += 1;
        return { sent: true };
      },
    },
    {
      deliver: async () => {
        delivered += 1;
      },
    },
  );

  // Failure path: keeps ticket open and propagates error.
  await assert.rejects(
    service.resendTicket(reqId, staff),
    /Chưa gửi được email/,
  );
  assert.equal(state.request.status, "ASSIGNED");

  // Success path: immediately transitions to RESOLVED + broadcasts + triggers notification delivery.
  shouldFail = false;
  const result = await service.resendTicket(reqId, staff);
  assert.equal(result.sent, true);
  assert.equal(result.emailSentCount, 2);
  assert.equal(result.item.status, "RESOLVED");
  assert.equal(state.request.status, "RESOLVED");
  assert.ok(
    state.request.messages.some((m) => m.body.includes("(lần 2) — Thành công")),
  );
  assert.ok(broadcasts.some((b) => b.kind === "UPD" && b.r === "RESOLVED"));
  assert.equal(delivered, 1);
});

test("PaymentLifecycleEvents immediately triggers resolvePaymentsForOrder without waiting for interval", async () => {
  const events = new PaymentLifecycleEvents();
  const resolvedOrders = [];
  const service = new SupportService(
    {},
    undefined,
    undefined,
    undefined,
    events,
  );
  service.resolvePaymentsForOrder = async (orderId) => {
    resolvedOrders.push(orderId);
  };
  service.onModuleInit();
  const oid = randomUUID();
  events.emitOrderFinancialSettled(oid);
  await new Promise((r) => setTimeout(r, 15));
  assert.deepEqual(resolvedOrders, [oid]);
  service.onModuleDestroy();
});

test("checkPayment reports unpaid summary and auto-resolves PAYMENT_NO_TICKET when ticket is issued", async () => {
  const customer = { id: randomUUID(), role: "CUSTOMER" };
  const admin = { id: randomUUID(), role: "ADMIN" };
  const reqId = randomUUID();
  const order = makeOrder(randomUUID(), customer.id, {
    status: "EXPIRED",
    ticket: null,
    payments: [
      {
        id: randomUUID(),
        kind: "INTENT",
        status: "EXPIRED",
        operationState: "PROCESSING",
        issueReason: null,
        createdAt: new Date("2026-12-08T09:00:00Z"),
        paidAt: null,
        expectedAmount: { toString: () => "100000" },
        receivedAmount: null,
        snapshot: {},
        notificationState: {},
      },
    ],
  });
  const { db, state } = makeMockDb({
    id: reqId,
    orderId: order.id,
    assigneeId: admin.id,
    paymentId: null,
    seatCode: null,
    type: "PAYMENT_NO_TICKET",
    status: "ESCALATED",
    adminQueue: true,
    createdAt: new Date("2026-12-08T09:15:00Z"),
    updatedAt: new Date("2026-12-08T09:15:00Z"),
    order,
    messages: [],
  });

  let issueOnCheck = false;
  const service = new SupportService(db, undefined, {
    check: async () => {
      if (issueOnCheck) {
        state.request.order.status = "PAID";
        state.request.order.ticket = {
          id: randomUUID(),
          bookingCode: "N8ISSUED",
          status: "VALID",
          issuedAt: new Date(),
          checkedInAt: null,
          checkedInBy: null,
          emailSentAt: null,
          emailSentCount: 0,
          snapshot: {},
        };
      }
      return { item: {} };
    },
  });
  service.resolvePaymentsForOrder = async () => {
    if (state.request.order.ticket) state.request.status = "RESOLVED";
  };

  // Unpaid case
  const unpaid = await service.checkPayment(reqId, admin);
  assert.equal(unpaid.paid, false);
  assert.equal(unpaid.ticketIssued, false);
  assert.match(unpaid.summary, /chưa ghi nhận/i);
  assert.equal(state.request.status, "ESCALATED");

  // Paid & issued case
  issueOnCheck = true;
  const paid = await service.checkPayment(reqId, admin);
  assert.equal(paid.paid, true);
  assert.equal(paid.ticketIssued, true);
  assert.equal(paid.item.status, "RESOLVED");
  assert.match(paid.summary, /tự động chuyển Đã giải quyết/i);
});

test("supportOrders returns expired PayOS orders and excludes ineligible orders", async () => {
  const userId = randomUUID();
  const now = new Date();
  const expiredWithIntent = {
    id: randomUUID(),
    status: "EXPIRED",
    totalAmount: { toString: () => "110000" },
    expiresAt: new Date(now.getTime() - 600_000),
    showtime: {
      startAt: new Date(now.getTime() + 3_600_000),
      endAt: new Date(now.getTime() + 10_800_000),
      movie: { title: "Phim hết hạn có QR" },
      auditorium: { name: "Phòng 2" },
    },
    seats: [{ seatCode: "C3" }],
    ticket: null,
    payments: [
      {
        id: randomUUID(),
        kind: "INTENT",
        status: "EXPIRED",
        operationState: "PROCESSING",
        paymentCode: "N8100001",
        createdAt: new Date(now.getTime() - 1_200_000),
      },
    ],
    supportRequests: [],
  };
  const refundedSucceeded = {
    id: randomUUID(),
    status: "REFUNDED",
    totalAmount: { toString: () => "100000" },
    expiresAt: new Date(now.getTime() - 600_000),
    showtime: {
      startAt: new Date(now.getTime() + 3_600_000),
      endAt: new Date(now.getTime() + 10_800_000),
      movie: { title: "Phim đã hoàn xong" },
      auditorium: { name: "Phòng 3" },
    },
    seats: [{ seatCode: "D4" }],
    ticket: { id: randomUUID(), bookingCode: "N8REF", status: "REFUNDED" },
    payments: [
      {
        id: randomUUID(),
        kind: "REFUND",
        status: "RESOLVED",
        operationState: "SUCCEEDED",
        paymentCode: "REF-1",
        createdAt: new Date(now.getTime() - 300_000),
      },
    ],
    supportRequests: [],
  };
  const service = new SupportService({
    order: {
      findMany: async () => [expiredWithIntent, refundedSucceeded],
    },
  });
  const res = await service.supportOrders(userId);
  assert.equal(res.items.length, 1);
  assert.equal(res.items[0].id, expiredWithIntent.id);
  assert.deepEqual(res.items[0].eligibleTypes, ["PAYMENT_NO_TICKET"]);
  assert.equal(res.items[0].hasPaymentIntent, true);
});

test("Socket.IO /support isolates internal messages from Customer and keeps / BookingGateway Customer-only", async () => {
  const customerId = randomUUID();
  const staffId = randomUUID();
  const adminId = randomUUID();
  const financialThreadId = randomUUID();
  const feedbackThreadId = randomUUID();

  const users = new Map([
    [makeJwt(customerId), { id: customerId, role: "CUSTOMER" }],
    [makeJwt(staffId), { id: staffId, role: "STAFF" }],
    [makeJwt(adminId), { id: adminId, role: "ADMIN" }],
  ]);
  const tokens = Object.fromEntries(
    [...users.entries()].map(([token, u]) => [u.role, token]),
  );

  const threads = [
    {
      id: financialThreadId,
      type: "PAYMENT_NO_TICKET",
      adminQueue: true,
      order: { userId: customerId },
    },
    {
      id: feedbackThreadId,
      type: "SERVICE_FEEDBACK",
      adminQueue: true,
      order: { userId: customerId },
    },
  ];

  const module = await Test.createTestingModule({
    providers: [
      BookingGateway,
      SupportGateway,
      {
        provide: AuthService,
        useValue: {
          authenticate: async (token) => {
            const u = users.get(token);
            if (!u) throw new Error("INVALID");
            return u;
          },
        },
      },
      {
        provide: PrismaService,
        useValue: {
          supportRequest: {
            findFirst: async ({ where }) => {
              const found = threads.find((t) => t.id === where.id);
              if (!found) return null;
              if (
                where.order?.userId &&
                found.order.userId !== where.order.userId
              )
                return null;
              if (where.type?.not && found.type === where.type.not) return null;
              return { id: found.id };
            },
          },
        },
      },
    ],
  }).compile();

  const app = module.createNestApplication();
  await app.listen(0, "127.0.0.1");
  const baseUrl = await app.getUrl();
  const supportGateway = module.get(SupportGateway);

  const connect = (namespace, token) =>
    new Promise((resolve, reject) => {
      const s = io(`${baseUrl}${namespace}`, {
        path: "/socket.io/",
        transports: ["websocket"],
        auth: { token },
        reconnection: false,
      });
      s.once("connect", () => resolve(s));
      s.once("connect_error", (err) => {
        s.close();
        reject(err);
      });
    });

  const sockets = [];
  try {
    // Default BookingGateway '/' MUST still reject STAFF.
    await assert.rejects(connect("/", tokens.STAFF), /AUTH_REQUIRED/);

    // All 3 roles connect to '/support'.
    const customerSock = await connect("/support", tokens.CUSTOMER);
    const staffSock = await connect("/support", tokens.STAFF);
    const adminSock = await connect("/support", tokens.ADMIN);
    sockets.push(customerSock, staffSock, adminSock);

    const join = (sock, id) =>
      new Promise((resolve) => sock.emit("JOIN_SUPPORT", id, resolve));

    // Staff is denied joining SERVICE_FEEDBACK.
    assert.deepEqual(await join(staffSock, feedbackThreadId), {
      joined: false,
    });

    // All 3 join the financial thread.
    assert.equal((await join(customerSock, financialThreadId)).joined, true);
    assert.equal((await join(staffSock, financialThreadId)).joined, true);
    assert.equal((await join(adminSock, financialThreadId)).joined, true);

    const received = { CUSTOMER: [], STAFF: [], ADMIN: [] };
    customerSock.on("SUPPORT_MESSAGE", (p) => received.CUSTOMER.push(p));
    staffSock.on("SUPPORT_MESSAGE", (p) => received.STAFF.push(p));
    adminSock.on("SUPPORT_MESSAGE", (p) => received.ADMIN.push(p));

    const target = {
      requestId: financialThreadId,
      ownerUserId: customerId,
      type: "PAYMENT_NO_TICKET",
      status: "ESCALATED",
      adminQueue: true,
      assigneeId: adminId,
      updatedAt: new Date().toISOString(),
    };

    // 1. Internal message -> ONLY Staff & Admin receive it, NEVER Customer!
    supportGateway.publishMessage(target, {
      id: randomUUID(),
      authorRole: "ADMIN",
      body: "Nội bộ: khách chưa chuyển tiền trên PayOS",
      createdAt: new Date().toISOString(),
      isInternal: true,
    });

    // 2. Public message -> ALL 3 receive it!
    supportGateway.publishMessage(target, {
      id: randomUUID(),
      authorRole: "STAFF",
      body: "Chào bạn, rạp đã kiểm tra đơn thanh toán giúp bạn",
      createdAt: new Date().toISOString(),
      isInternal: false,
    });

    await new Promise((r) => setTimeout(r, 150));

    assert.equal(received.CUSTOMER.length, 1);
    assert.equal(received.CUSTOMER[0].message.isInternal, false);
    assert.equal(
      received.CUSTOMER[0].message.body,
      "Chào bạn, rạp đã kiểm tra đơn thanh toán giúp bạn",
    );
    assert.equal(received.STAFF.length, 2);
    assert.equal(received.STAFF[0].message.isInternal, true);
    assert.equal(received.ADMIN.length, 2);
    assert.equal(received.ADMIN[0].message.isInternal, true);
  } finally {
    for (const s of sockets) s.close();
    await app.close();
  }
});
