import { Injectable, Logger } from "@nestjs/common";
import { ConfigService } from "@nestjs/config";
import { Interval } from "@nestjs/schedule";
import { MailService } from "../auth/mail.service.js";
import { FcmService } from "../notifications/fcm.service.js";
import { notificationRetryAt } from "../notifications/notifications.service.js";
import { PrismaService } from "../prisma.service.js";
import { jsonRecord } from "./operations.service.js";

const notices: Record<
  string,
  {
    title: string;
    text: string;
    email?: boolean;
    audience?: "ADMIN" | "STAFF" | "CUSTOMER";
  }
> = {
  ADMIN_NEW: {
    title: "Yêu cầu hỗ trợ mới",
    text: "Mở hộp hỗ trợ Admin để xem yêu cầu.",
    audience: "ADMIN",
  },
  STAFF_NEW: {
    title: "Yêu cầu hỗ trợ mới từ khách",
    text: "Mở hộp hỗ trợ Staff để tiếp nhận và phản hồi.",
    audience: "STAFF",
  },
  INTERNAL_ADMIN: {
    title: "Tin nhắn nội bộ từ Staff",
    text: "Staff vừa gửi trao đổi nội bộ trong một yêu cầu hỗ trợ.",
    audience: "ADMIN",
  },
  INTERNAL_STAFF: {
    title: "Tin nhắn nội bộ từ Admin",
    text: "Admin vừa phản hồi nội bộ trong một yêu cầu hỗ trợ.",
    audience: "STAFF",
  },
  FOUND_ITEM: {
    title: "Có cập nhật về đồ thất lạc",
    text: "Rạp đã ghi nhận món đồ tại ghế của bạn. Bạn có thể xem chi tiết và trả lời trong mục Hỗ trợ trên ứng dụng.",
    email: true,
    audience: "CUSTOMER",
  },
  CUSTOMER_REPLY: {
    title: "N8 Cineplex đã trả lời",
    text: "Mở mục Hỗ trợ để xem phản hồi mới.",
    audience: "CUSTOMER",
  },
  RESOLVED: {
    title: "Yêu cầu đã được giải quyết",
    text: "Mở mục Hỗ trợ trong ứng dụng để xem kết quả.",
    email: true,
    audience: "CUSTOMER",
  },
};

@Injectable()
export class SupportNotifications {
  private running = false;
  private readonly logger = new Logger(SupportNotifications.name);

  constructor(
    private readonly db: PrismaService,
    private readonly config: ConfigService,
    private readonly fcm: FcmService,
    private readonly mail: MailService,
  ) {}

  @Interval(15000)
  async deliver() {
    const push = this.config.get<boolean>("FCM_ENABLED") === true;
    const email =
      this.config.get<boolean>("TRANSACTION_EMAIL_ENABLED") === true;
    if (this.running || (!push && !email)) return;
    this.running = true;
    try {
      const now = new Date();
      const rows = await this.db.supportMessage.findMany({
        where: {
          notice: { not: null },
          nextAttemptAt: { lte: now },
          OR: [{ leaseUntil: null }, { leaseUntil: { lte: now } }],
        },
        select: { id: true },
        orderBy: { nextAttemptAt: "asc" },
        take: 10,
      });
      for (const { id } of rows) {
        const leaseUntil = new Date(Date.now() + 180000);
        const lease = await this.db.supportMessage.updateMany({
          where: {
            id,
            nextAttemptAt: { lte: now },
            OR: [{ leaseUntil: null }, { leaseUntil: { lte: now } }],
          },
          data: { leaseUntil },
        });
        if (!lease.count) continue;
        try {
          await this.deliverMessage(id, leaseUntil, push, email);
        } catch {
          this.logger.warn("Support notice delivery will be retried.");
          await this.db.supportMessage.updateMany({
            where: { id, leaseUntil },
            data: {
              leaseUntil: null,
              nextAttemptAt: notificationRetryAt(3, new Date()),
            },
          });
        }
      }
    } finally {
      this.running = false;
    }
  }

  private async deliverMessage(
    id: string,
    leaseUntil: Date,
    push: boolean,
    email: boolean,
  ) {
    const message = await this.db.supportMessage.findUniqueOrThrow({
      where: { id },
      include: {
        request: {
          include: {
            order: {
              include: {
                user: {
                  select: {
                    id: true,
                    isActive: true,
                    emailVerifiedAt: true,
                    email: true,
                    fcmToken: true,
                  },
                },
              },
            },
          },
        },
      },
    });
    const notice = notices[message.notice ?? ""];
    const state = jsonRecord(message.delivery);
    const pushed = jsonRecord(state.pushed);
    const owner = message.request.order.user;
    const audience = notice?.audience ?? "CUSTOMER";
    const sendPush = push && (audience !== "CUSTOMER" || owner.isActive);
    const sendEmail =
      email &&
      audience === "CUSTOMER" &&
      notice?.email &&
      owner.isActive &&
      !!owner.emailVerifiedAt;
    if (!notice || (!sendPush && !sendEmail)) {
      // Keep the event available if the relevant notification channel is turned on later.
      await this.db.supportMessage.updateMany({
        where: { id, leaseUntil },
        data: {
          leaseUntil: null,
          nextAttemptAt: notice ? notificationRetryAt(7, new Date()) : null,
        },
      });
      return;
    }

    const recipients = !sendPush
      ? []
      : audience === "ADMIN"
        ? await this.db.user.findMany({
            where: { role: "ADMIN", isActive: true },
            select: { id: true, fcmToken: true },
          })
        : audience === "STAFF"
          ? await this.db.user.findMany({
              where: { role: "STAFF", isActive: true },
              select: { id: true, fcmToken: true },
            })
          : [owner];
    let sentEmail = state.emailSent === true;
    if (sendEmail && !sentEmail)
      sentEmail = await this.mail.sendTransaction(owner.email, {
        subject: notice.title,
        text: notice.text,
        html: "<p>" + notice.text + "</p>",
        messageId: "<support-" + id + "@n8-cineplex.local>",
      });
    for (const recipient of recipients) {
      if (pushed[recipient.id] === true || !recipient.fcmToken) continue;
      if (
        await this.fcm.send(
          recipient.id,
          recipient.fcmToken,
          notice.title,
          notice.text,
          message.requestId,
          "SUPPORT",
        )
      )
        pushed[recipient.id] = true;
    }
    const attempts = Number(state.attempts ?? 0) + 1;
    const completed =
      (!sendEmail || sentEmail) &&
      recipients.every((r) => pushed[r.id] === true);
    await this.db.supportMessage.updateMany({
      where: { id, leaseUntil },
      data: {
        delivery: {
          emailSent: sentEmail,
          pushed: Object.fromEntries(
            Object.keys(pushed).map((id) => [id, true]),
          ),
          attempts,
        },
        leaseUntil: null,
        nextAttemptAt:
          completed || attempts >= 10
            ? null
            : notificationRetryAt(attempts, new Date()),
      },
    });
  }
}
