import test from "node:test";
import assert from "node:assert/strict";
import { randomBytes, randomUUID } from "node:crypto";
import { ConfigService } from "@nestjs/config";
import { AuthService } from "../../dist/auth/auth.service.js";
import { PrismaService } from "../../dist/prisma.service.js";
import { OperationsService } from "../../dist/operations/operations.service.js";
import { OperationsAdminService } from "../../dist/operations/admin.service.js";
import { SupportNotifications } from "../../dist/operations/support-notifications.js";
import { SupportService } from "../../dist/operations/support.service.js";
import {
  ticketQrPayload,
  tokenHash,
} from "../../dist/payments/payment-domain.js";

const endpoint = new URL(
  process.env.DATABASE_URL ?? "postgresql://invalid.invalid",
);
if (endpoint.hostname !== "127.0.0.1" || endpoint.pathname !== "/n8_staff_test")
  throw new Error(
    "Only the disposable localhost n8_staff_test database is allowed",
  );
const secret = randomBytes(32).toString("hex");
const config = new ConfigService({
  DATABASE_URL: endpoint.toString(),
  TICKET_QR_SECRET: secret,
  JWT_ACCESS_SECRET: randomBytes(32).toString("hex"),
  JWT_REFRESH_SECRET: randomBytes(32).toString("hex"),
  JWT_EMAIL_SECRET: randomBytes(32).toString("hex"),
  FCM_ENABLED: true,
  TRANSACTION_EMAIL_ENABLED: true,
});
const db = new PrismaService(config);
const operations = new OperationsService(db, config, {}, {});
const support = new SupportService(db);
const administration = new OperationsAdminService(db, {}, config);

async function account(role = "CUSTOMER") {
  const id = randomUUID();
  return db.user.create({
    data: {
      id,
      role,
      fullName: role,
      email: id + "@fixture.invalid",
      emailVerifiedAt: new Date(),
      fcmToken: "fixture-" + id,
    },
  });
}

async function orderFor(user, { past = false, status = "PAID" } = {}) {
  const movie = await db.movie.create({
    data: {
      title: "Staff test movie",
      durationMinutes: 90,
      ageRating: "P",
      sourceUrl: "https://fixture.invalid/" + randomUUID(),
    },
  });
  const auditorium = await db.auditorium.create({
    data: { name: "Staff test room", type: "STANDARD", capacity: 1 },
  });
  const start = new Date(Date.now() + (past ? -120 : 40) * 60_000);
  const show = await db.showtime.create({
    data: {
      movieId: movie.id,
      auditoriumId: auditorium.id,
      startAt: start,
      endAt: new Date(+start + 90 * 60_000),
      format: "STANDARD_2D",
      basePrice: 100000,
      sourceKey: randomUUID(),
    },
  });
  const seat = await db.showtimeSeat.create({
    data: {
      showtimeId: show.id,
      seatCode: "A1",
      rowName: "A",
      seatNumber: 1,
      seatType: "NORMAL",
      price: 100000,
      status: status === "PAID" ? "SOLD" : "AVAILABLE",
    },
  });
  const order = await db.order.create({
    data: {
      userId: user.id,
      showtimeId: show.id,
      status,
      subtotal: 100000,
      totalAmount: 100000,
      expiresAt: new Date(Date.now() + 600_000),
      seats: {
        create: {
          showtimeSeatId: seat.id,
          seatCode: "A1",
          price: 100000,
          status: status === "PAID" ? "ACTIVE" : "REFUNDED",
        },
      },
    },
  });
  const id = randomUUID();
  const payload = ticketQrPayload(id, secret);
  const ticket = await db.ticket.create({
    data: {
      id,
      orderId: order.id,
      bookingCode: "N8" + id.replaceAll("-", "").slice(0, 16).toUpperCase(),
      qrTokenHash: tokenHash(payload),
      expiresAt: new Date(+start + 30 * 60_000),
      snapshot: { comboItems: [{ name: "Combo thử", quantity: 2 }] },
      status:
        status === "REFUND_PENDING"
          ? "REFUND_PENDING"
          : past
            ? "EXPIRED"
            : "VALID",
    },
  });
  return { order, show, payload, ticket };
}

test("operations transactions, support ownership, fake delivery and dashboard on PostgreSQL", async (t) => {
  try {
    const [customer, other, staff, otherStaff, admin] = await Promise.all([
      account(),
      account(),
      account("STAFF"),
      account("STAFF"),
      account("ADMIN"),
    ]);
    const upcoming = await orderFor(customer);
    const past = await orderFor(customer, { past: true });
    const refunded = await orderFor(customer, {
      past: true,
      status: "REFUND_PENDING",
    });
    await t.test(
      "Staff invitation sets a password once and lock revokes the old session",
      async () => {
        const email = randomUUID() + "@fixture.invalid";
        let resetToken;
        const auth = new AuthService(db, config, {
          send: async (recipient, type, token) => {
            assert.equal(recipient, email);
            assert.equal(type, "reset");
            resetToken = token;
            return true;
          },
        });
        const staffAdmin = new OperationsAdminService(db, auth, config);
        const invitation = await staffAdmin.createStaff({
          email,
          fullName: "Invited fixture",
        });
        assert.equal(invitation.sent, true);
        const credentials = {
          email,
          password: randomBytes(12).toString("hex"),
          portal: "STAFF",
        };
        await assert.rejects(
          auth.login(credentials),
          (error) => error.getStatus() === 401,
        );
        await auth.reset(resetToken, credentials.password);
        await assert.rejects(
          auth.reset(resetToken, credentials.password),
          (error) => error.getStatus() === 401,
        );
        const session = await auth.login(credentials);
        assert.equal(
          (await auth.authenticate(session.accessToken)).role,
          "STAFF",
        );
        await staffAdmin.status(invitation.id, false);
        await assert.rejects(
          auth.authenticate(session.accessToken),
          (error) => error.getStatus() === 401,
        );
        await staffAdmin.status(invitation.id, true);
        await assert.rejects(
          auth.authenticate(session.accessToken),
          (error) => error.getStatus() === 401,
        );
        await assert.rejects(
          auth.refresh(session.refreshToken),
          (error) => error.getStatus() === 401,
        );
        assert.equal((await auth.login(credentials)).user.role, "STAFF");
      },
    );
    await t.test(
      "concurrent staff scans record one operator and one combo redemption",
      async () => {
        const results = await Promise.allSettled([
          operations.scan(upcoming.payload, staff.id),
          operations.scan(upcoming.payload, otherStaff.id),
        ]);
        assert.equal(
          results.filter((row) => row.status === "fulfilled").length,
          1,
        );
        assert.equal(
          results.find((row) => row.status === "rejected").reason.getResponse()
            .code,
          "ALREADY_CHECKED_IN",
        );
        const t = await db.ticket.findUniqueOrThrow({
          where: { id: upcoming.ticket.id },
        });
        assert.equal(t.status, "USED");
        assert.ok([staff.id, otherStaff.id].includes(t.checkedInById));
        assert.equal(+t.checkedInAt, +t.comboRedeemedAt);
        const { items } = await operations.search(
          upcoming.ticket.bookingCode,
          "STAFF",
        );
        assert.equal(items.length, 1);
        assert.ok(items[0].emailMasked.includes("***@"));
        assert.equal(JSON.stringify(items).includes(customer.email), false);
        assert.equal(JSON.stringify(items).includes(upcoming.payload), false);
      },
    );
    await t.test(
      "lost-item report picks the eligible seat and queues exactly one message on replay",
      async () => {
        const body = {
          showtimeId: past.show.id,
          seatCode: "A1",
          message: "Một áo khoác",
          requestId: randomUUID(),
        };
        assert.deepEqual(await support.seats(past.show.id), { items: ["A1"] });
        await support.found(body, staff);
        await support.found(body, staff);
        const thread = (await support.get(body.requestId, customer)).item;
        assert.equal(thread.status, "WAITING_CUSTOMER");
        assert.equal(thread.messages.length, 1);
        assert.equal(thread.order.emailMasked, undefined);
        await assert.rejects(
          support.get(body.requestId, other),
          (error) => error.getStatus() === 404,
        );
        await assert.rejects(
          support.found(
            { ...body, showtimeId: refunded.show.id, requestId: randomUUID() },
            staff,
          ),
          (error) => error.getStatus() === 404,
        );
        await support.reply(
          thread.id,
          { message: "Tôi sẽ đến nhận", requestId: randomUUID() },
          customer,
        );
        assert.equal(
          (await support.get(thread.id, staff)).item.status,
          "ASSIGNED",
        );
      },
    );
    await t.test(
      "feedback goes to Admin; money issue closes after its own payment succeeds",
      async () => {
        const feedback = await support.create(
          {
            orderId: past.order.id,
            type: "SERVICE_FEEDBACK",
            requestId: randomUUID(),
            message: "Góp ý thử",
          },
          customer,
        );
        assert.equal(feedback.item.status, "ESCALATED");
        await assert.rejects(
          support.get(feedback.item.id, staff),
          (error) => error.getStatus() === 404,
        );
        assert.equal(
          (await support.get(feedback.item.id, admin)).item.type,
          "SERVICE_FEEDBACK",
        );
        const payment = await db.payment.create({
          data: {
            kind: "REFUND",
            orderId: refunded.order.id,
            expectedAmount: 100000,
            expiresAt: new Date(),
            createdAt: new Date(Date.now() - 120_000),
            status: "NEEDS_ADMIN",
            operationState: "NEEDS_REVIEW",
            paymentCode: randomUUID(),
          },
        });
        const request = await support.create(
          {
            orderId: refunded.order.id,
            requestId: randomUUID(),
            type: "REFUND",
            message: "Chưa nhận hoàn",
          },
          customer,
        );
        await support.action(request.item.id, { action: "CLAIM" }, staff);
        await support.action(request.item.id, { action: "ESCALATE" }, staff);
        assert.equal(
          (await support.get(request.item.id, admin)).item.paymentId,
          payment.id,
        );
        await support.resolvePayments();
        assert.equal(
          (await support.get(request.item.id, admin)).item.status,
          "ESCALATED",
        );
        await db.payment.update({
          where: { id: payment.id },
          data: {
            status: "RESOLVED",
            operationState: "SUCCEEDED",
            paidAt: new Date(),
          },
        });
        await support.resolvePayments();
        assert.equal(
          (await support.get(request.item.id, customer)).item.status,
          "RESOLVED",
        );
        const pushed = [],
          emailed = [];
        const notices = new SupportNotifications(
          db,
          config,
          {
            send: async (
              userId,
              _token,
              _title,
              _text,
              requestId,
              destination,
            ) => {
              pushed.push({ userId, requestId, destination });
              return true;
            },
          },
          {
            sendTransaction: async (email, message) => {
              emailed.push({ email, subject: message.subject });
              return true;
            },
          },
        );
        await notices.deliver();
        const first = pushed.length;
        await notices.deliver();
        assert.equal(pushed.length, first);
        assert.ok(
          pushed.some(
            (event) =>
              event.userId === admin.id && event.requestId === feedback.item.id,
          ),
        );
        assert.ok(
          pushed.some(
            (event) =>
              event.userId === customer.id &&
              event.requestId === request.item.id,
          ),
        );
        assert.ok(emailed.every((entry) => entry.email === customer.email));
        const dashboard = (await administration.dashboard(30)).item;
        assert.ok(dashboard.soldSeats >= 3);
        assert.ok(dashboard.supportByType.SERVICE_FEEDBACK >= 1);
        assert.ok(Number(dashboard.refunded) >= 100000);
      },
    );
  } finally {
    await db.$disconnect();
  }
});
