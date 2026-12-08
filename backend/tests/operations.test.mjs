import test from "node:test";
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import { ValidationPipe } from "@nestjs/common";
import { ConfigService } from "@nestjs/config";
import { Test } from "@nestjs/testing";
import { AuthService } from "../dist/auth/auth.service.js";
import { JwtGuard, RoleGuard } from "../dist/auth/guards.js";
import {
  OperationsService,
  maskedEmail,
} from "../dist/operations/operations.service.js";
import { OperationsAdminService } from "../dist/operations/admin.service.js";
import {
  SupportService,
  supportTypes,
} from "../dist/operations/support.service.js";
import {
  OperationsController,
  OperationsAdminController,
  SupportController,
} from "../dist/operations/operations.controller.js";
import { ticketQrPayload, tokenHash } from "../dist/payments/payment-domain.js";

test("support eligibility is checked against the order, the refund and the showtime", () => {
  const now = new Date("2026-12-06T12:00:00Z");
  const base = {
    status: "PENDING_PAYMENT",
    ticket: null,
    payments: [],
    expiresAt: new Date(+now + 60_000),
    showtime: {
      startAt: new Date(+now + 600_000),
      endAt: new Date(+now + 7_200_000),
    },
  };
  assert.deepEqual(supportTypes(base, now), ["PAYMENT_NO_TICKET", "VOUCHER"]);
  assert.deepEqual(supportTypes({ ...base, status: "EXPIRED" }, now), [
    "PAYMENT_NO_TICKET",
  ]);
  assert.deepEqual(supportTypes({ ...base, status: "PAID", ticket: {} }, now), [
    "TICKET_EMAIL",
    "ACCESSIBILITY",
  ]);
  assert.deepEqual(
    supportTypes(
      {
        ...base,
        status: "PAID",
        ticket: {},
        showtime: {
          startAt: new Date(+now - 7_200_000),
          endAt: new Date(+now - 1),
        },
      },
      now,
    ),
    ["TICKET_EMAIL", "LOST_ITEM", "SERVICE_FEEDBACK"],
  );
  // Refund < 60s must NOT unlock REFUND support yet.
  assert.deepEqual(
    supportTypes(
      {
        ...base,
        status: "REFUND_PENDING",
        ticket: {},
        payments: [
          {
            kind: "REFUND",
            operationState: "PROCESSING",
            createdAt: new Date(+now - 59_000),
          },
        ],
      },
      now,
    ),
    [],
  );
  // Refund already SUCCEEDED must NOT unlock REFUND support.
  assert.deepEqual(
    supportTypes(
      {
        ...base,
        status: "REFUNDED",
        ticket: {},
        payments: [
          {
            kind: "REFUND",
            operationState: "SUCCEEDED",
            createdAt: new Date(+now - 120_000),
          },
        ],
      },
      now,
    ),
    [],
  );
  // Refund >= 60s and not SUCCEEDED unlocks REFUND support.
  assert.deepEqual(
    supportTypes(
      {
        ...base,
        status: "REFUND_PENDING",
        ticket: {},
        payments: [
          {
            kind: "REFUND",
            operationState: "PROCESSING",
            createdAt: new Date(+now - 60_000),
          },
        ],
      },
      now,
    ),
    ["REFUND"],
  );
  assert.equal(maskedEmail("customer@example.invalid"), "c***@example.invalid");
});

test("Staff scan validates the signed QR and commits check-in and combo in one update", async () => {
  const now = new Date();
  const ticketId = randomUUID(),
    orderId = randomUUID(),
    staffId = randomUUID();
  const secret = "offline test only".repeat(4);
  const payload = ticketQrPayload(ticketId, secret);
  const calls = [];
  const ticket = {
    id: ticketId,
    bookingCode: "N8FIXTURE",
    status: "VALID",
    checkedInAt: null,
    expiresAt: new Date(+now + 600_000),
    snapshot: {
      comboItems: [
        { name: "Combo A", quantity: 2 },
        { name: "Combo B", quantity: 1 },
      ],
    },
  };
  const order = {
    status: "PAID",
    ticket,
    comboItems: [],
    seats: [{ status: "ACTIVE", seatCode: "B2" }],
    showtime: {
      status: "ACTIVE",
      startAt: new Date(+now + 300_000),
      movie: { title: "Fixture" },
    },
  };
  const tx = {
    ticket: {
      async findUnique({ where }) {
        assert.deepEqual(where, {
          id: ticketId,
          qrTokenHash: tokenHash(payload),
        });
        return {
          order: {
            id: orderId,
            userId: randomUUID(),
            showtimeId: randomUUID(),
          },
        };
      },
      async updateMany({ where, data }) {
        assert.equal(where.status, "VALID");
        assert.equal(where.checkedInAt, null);
        calls.push(data);
        Object.assign(ticket, data);
        return { count: 1 };
      },
    },
    order: { findUniqueOrThrow: async () => order },
    user: { findFirst: async () => ({ fullName: "Fixture Staff" }) },
    $queryRaw: async (query) => (Array.isArray(query) ? [{ now }] : []),
  };
  let lock = Promise.resolve();
  const service = new OperationsService(
    {
      $transaction(callback) {
        const job = lock.then(() => callback(tx));
        lock = job.catch(() => {});
        return job;
      },
    },
    new ConfigService({ TICKET_QR_SECRET: secret }),
    {},
    {},
  );
  await assert.rejects(
    service.scan(payload.slice(0, -1), staffId),
    (error) => error.getStatus() === 400,
  );
  const results = await Promise.allSettled([
    service.scan(payload, staffId),
    service.scan(payload, staffId),
  ]);
  assert.equal(results.filter((r) => r.status === "fulfilled").length, 1);
  assert.deepEqual(results[0].value.item.combos, [
    { name: "Combo A", quantity: 2 },
    { name: "Combo B", quantity: 1 },
  ]);
  assert.equal(results[1].reason.getResponse().code, "ALREADY_CHECKED_IN");
  assert.equal(calls.length, 1);
  assert.equal(calls[0].checkedInById, staffId);
  assert.equal(+calls[0].checkedInAt, +calls[0].comboRedeemedAt);
});

test("real HTTP guards isolate Customer, Staff and Admin operations", async () => {
  const userIds = {
    ADMIN: randomUUID(),
    STAFF: randomUUID(),
    CUSTOMER: randomUUID(),
  };
  const calls = [];
  const module = await Test.createTestingModule({
    controllers: [
      OperationsController,
      SupportController,
      OperationsAdminController,
    ],
    providers: [
      JwtGuard,
      RoleGuard,
      {
        provide: AuthService,
        useValue: {
          authenticate: async (token) => ({ role: token, id: userIds[token] }),
        },
      },
      {
        provide: OperationsService,
        useValue: {
          search: async (query, role) => {
            calls.push([query, role]);
            return { items: [] };
          },
          scan: async (_, actor) => ({ actor }),
        },
      },
      {
        provide: OperationsAdminService,
        useValue: { dashboard: async (days) => ({ days }) },
      },
      {
        provide: SupportService,
        useValue: {
          list: async (user) => ({ actor: user.id }),
          create: async (_, user) => ({ actor: user.id }),
          supportOrders: async (userId) => ({ actor: userId }),
          resendTicket: async (id, user) => ({ id, actor: user.id }),
          checkPayment: async (id, user) => ({ id, actor: user.id }),
        },
      },
    ],
  }).compile();
  const app = module.createNestApplication();
  app.useGlobalPipes(
    new ValidationPipe({
      transform: true,
      whitelist: true,
      forbidNonWhitelisted: true,
    }),
  );
  await app.listen(0, "127.0.0.1");
  const url = await app.getUrl();
  const send = (path, role, body) =>
    fetch(url + path, {
      method: body ? "POST" : "GET",
      headers: {
        ...(role ? { authorization: "Bearer " + role } : {}),
        ...(body ? { "content-type": "application/json" } : {}),
      },
      body: body ? JSON.stringify(body) : undefined,
    });
  try {
    assert.equal(
      (await send("/staff/orders/search", null, { q: "ABC" })).status,
      401,
    );
    assert.equal(
      (await send("/staff/orders/search", "CUSTOMER", { q: "ABC" })).status,
      403,
    );
    assert.equal(
      (await send("/staff/orders/search", "STAFF", { q: "ABC" })).status,
      200,
    );
    assert.deepEqual(calls, [["ABC", "STAFF"]]);
    assert.equal(
      (await send("/staff/tickets/scan", "ADMIN", { payload: "foo" })).status,
      403,
    );
    assert.equal(
      (
        await send("/staff/tickets/scan", "STAFF", {
          payload: "foo",
          userId: userIds.ADMIN,
        })
      ).status,
      400,
    );
    assert.deepEqual(
      await (
        await send("/staff/tickets/scan", "STAFF", { payload: "foo" })
      ).json(),
      { actor: userIds.STAFF },
    );
    assert.equal((await send("/admin/dashboard?days=30", "STAFF")).status, 403);
    assert.equal((await send("/admin/dashboard?days=31", "ADMIN")).status, 400);
    assert.deepEqual(
      await (await send("/admin/dashboard?days=30", "ADMIN")).json(),
      { days: 30 },
    );
    assert.equal(
      (
        await send("/support", "ADMIN", {
          requestId: randomUUID(),
          orderId: randomUUID(),
          type: "SERVICE_FEEDBACK",
          message: "fixture",
        })
      ).status,
      403,
    );
    assert.deepEqual(await (await send("/support", "CUSTOMER")).json(), {
      actor: userIds.CUSTOMER,
    });
    assert.deepEqual(await (await send("/support/orders", "CUSTOMER")).json(), {
      actor: userIds.CUSTOMER,
    });
    assert.equal((await send("/support/orders", "STAFF")).status, 403);
    const reqId = randomUUID();
    assert.equal(
      (await send(`/support/${reqId}/resend-ticket`, "CUSTOMER", {})).status,
      403,
    );
    assert.equal(
      (await send(`/support/${reqId}/resend-ticket`, "STAFF", {})).status,
      200,
    );
    assert.equal(
      (await send(`/support/${reqId}/check-payment`, "CUSTOMER", {})).status,
      403,
    );
    assert.equal(
      (await send(`/support/${reqId}/check-payment`, "ADMIN", {})).status,
      200,
    );
  } finally {
    await app.close();
  }
});
