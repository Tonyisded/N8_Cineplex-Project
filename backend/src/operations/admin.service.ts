import {
  BadRequestException,
  ConflictException,
  Injectable,
  NotFoundException,
} from "@nestjs/common";
import { ConfigService } from "@nestjs/config";
import { randomUUID } from "node:crypto";
import { mkdir, readFile, unlink, writeFile } from "node:fs/promises";
import path from "node:path";
import { AuthService } from "../auth/auth.service.js";
import { normalizeAvatar } from "../auth/avatar.service.js";
import { Prisma, type ComboStatus } from "../generated/prisma/client.js";
import { PrismaService } from "../prisma.service.js";
import type { CreateStaffDto } from "./dto.js";

const staffFields = {
  id: true,
  email: true,
  fullName: true,
  isActive: true,
  passwordHash: true,
} as const;

@Injectable()
export class OperationsAdminService {
  constructor(
    private readonly db: PrismaService,
    private readonly auth: AuthService,
    private readonly config: ConfigService,
  ) {}

  async staff() {
    const rows = await this.db.user.findMany({
      where: { role: "STAFF" },
      select: staffFields,
      orderBy: [{ fullName: "asc" }, { id: "asc" }],
    });
    return {
      items: rows.map(({ passwordHash, ...u }) => ({
        ...u,
        invited: !passwordHash,
      })),
    };
  }

  async createStaff(input: CreateStaffDto) {
    let staff;
    try {
      staff = await this.db.user.create({
        data: {
          email: input.email.toLowerCase(),
          fullName: input.fullName,
          role: "STAFF",
        },
      });
    } catch (error) {
      if (
        error instanceof Prisma.PrismaClientKnownRequestError &&
        error.code === "P2002"
      )
        throw new ConflictException("Email đã được dùng cho tài khoản khác.");
      throw error;
    }
    return { id: staff.id, sent: await this.auth.inviteStaff(staff) };
  }

  async invite(id: string) {
    const staff = await this.db.user.findFirst({
      where: { id, role: "STAFF", isActive: true, passwordHash: null },
    });
    if (!staff)
      throw new ConflictException("Tài khoản không còn chờ kích hoạt.");
    return { id, sent: await this.auth.inviteStaff(staff) };
  }

  async status(id: string, isActive: boolean) {
    const staff = await this.db.user.updateMany({
      where: { id, role: "STAFF", isActive: !isActive },
      data: {
        isActive,
        refreshTokenHash: null,
        fcmToken: null,
        staffSessionVersion: { increment: 1 },
      },
    });
    if (
      !staff.count &&
      !(await this.db.user.count({ where: { id, role: "STAFF" } }))
    )
      throw new NotFoundException("Không tìm thấy Staff.");
    return { id, isActive };
  }

  async comboStatus(id: string, status: ComboStatus) {
    const row = await this.db.combo.updateMany({
      where: { id },
      data: { status },
    });
    if (!row.count) throw new NotFoundException("Không tìm thấy combo.");
    return { id, status };
  }

  async comboPrice(id: string, price: string) {
    const row = await this.db.combo.updateMany({
      where: { id },
      data: { price },
    });
    if (!row.count) throw new NotFoundException("Không tìm thấy combo.");
    return { id };
  }

  private imageFile(id: string, name: string) {
    if (!/^[\da-f-]{36}\.webp$/i.test(name)) throw new NotFoundException();
    return path.join(
      this.config.getOrThrow<string>("AVATAR_UPLOAD_DIR"),
      "combos",
      id,
      name,
    );
  }

  async readImage(id: string, name: string) {
    try {
      return await readFile(this.imageFile(id, name));
    } catch {
      throw new NotFoundException();
    }
  }

  async comboImage(id: string, file?: Express.Multer.File) {
    if (
      !file ||
      !["image/jpeg", "image/png", "image/webp"].includes(file.mimetype)
    )
      throw new BadRequestException("Hãy chọn ảnh JPEG, PNG hoặc WebP.");
    const current = await this.db.combo.findUnique({
      where: { id },
      select: { imageUrl: true },
    });
    if (!current) throw new NotFoundException("Không tìm thấy combo.");
    const bytes = await normalizeAvatar(file.buffer);
    const name = randomUUID() + ".webp";
    const location = this.imageFile(id, name);
    await mkdir(path.dirname(location), { recursive: true });
    await writeFile(location, bytes, { flag: "wx" });
    const prefix =
      this.config.getOrThrow<string>("PUBLIC_BASE_URL") +
      "/assets/combos/" +
      id +
      "/";
    const imageUrl = prefix + name;
    try {
      const result = await this.db.combo.updateMany({
        where: { id, imageUrl: current.imageUrl },
        data: { imageUrl },
      });
      if (!result.count)
        throw new ConflictException("Ảnh combo đã thay đổi. Hãy tải lại.");
    } catch (error) {
      await unlink(location).catch(() => {});
      throw error;
    }
    const old = current.imageUrl?.startsWith(prefix)
      ? current.imageUrl.slice(prefix.length)
      : null;
    if (old && /^[\da-f-]{36}\.webp$/i.test(old))
      await unlink(this.imageFile(id, old)).catch(() => {});
    return { id, imageUrl };
  }

  async dashboard(days: number) {
    const [row] = await this.db.$queryRaw<
      {
        from: Date;
        to: Date;
        received: string;
        refunded: string;
        revenue: string;
        soldSeats: number;
        capacity: number;
        occupiedSeats: number;
        refundedSeats: number;
        expiredAdmissionSeats: number;
        noShowSeats: number;
        paidOrders: number;
        comboOrders: number;
        vouchers: number;
        supportByType: Record<string, number>;
      }[]
    >`
      WITH bounds AS (
        SELECT (date_trunc('day', now() AT TIME ZONE 'Asia/Ho_Chi_Minh') -
          (${days}::int - 1) * interval '1 day') AT TIME ZONE 'Asia/Ho_Chi_Minh' AS "from",
          now() AS "to"
      ), totals AS (
        SELECT COALESCE(SUM(p.received_amount) FILTER (
                 WHERE p.kind = 'RECEIPT' AND p.created_at >= b."from"), 0) AS received,
               COALESCE(SUM(CASE WHEN p.kind = 'RECEIPT' THEN p.received_amount ELSE p.expected_amount END)
                 FILTER (WHERE p.operation_state = 'SUCCEEDED' AND p.paid_at >= b."from"
                   AND (p.kind = 'REFUND' OR (p.kind = 'RECEIPT' AND p.status = 'RESOLVED'))), 0) AS refunded
        FROM payments p CROSS JOIN bounds b
        WHERE p.created_at < b."to"
      ), sold_orders AS (
        SELECT o.*, t.status AS ticket_status
        FROM orders o JOIN tickets t ON t.order_id = o.id CROSS JOIN bounds b
        WHERE t.issued_at >= b."from" AND t.issued_at < b."to"
      ), sold AS (
        SELECT count(*)::int AS orders,
          count(*) FILTER (WHERE combo_quantity > 0 OR combo_items <> '[]'::jsonb)::int AS combos,
          count(*) FILTER (WHERE voucher_code IS NOT NULL)::int AS vouchers
        FROM sold_orders
      ), seats AS (
        SELECT count(*)::int AS sold,
          count(*) FILTER (WHERE o.ticket_status = 'REFUNDED')::int AS refunded
        FROM order_seats os JOIN sold_orders o ON o.id = os.order_id
      ), show_seats AS (
        SELECT count(*) FILTER (WHERE ss.status <> 'BLOCKED')::int AS capacity,
          count(*) FILTER (WHERE ss.status = 'SOLD')::int AS occupied
        FROM showtime_seats ss JOIN showtimes s ON s.id = ss.showtime_id CROSS JOIN bounds b
        WHERE s.status = 'ACTIVE' AND s.start_at >= b."from" AND s.start_at < b."to"
      ), admissions AS (
        SELECT count(*)::int AS eligible,
          count(*) FILTER (WHERE t.checked_in_at IS NULL)::int AS absent
        FROM tickets t JOIN orders o ON o.id = t.order_id JOIN showtimes s ON s.id = o.showtime_id
        JOIN order_seats os ON os.order_id = o.id CROSS JOIN bounds b
        WHERE s.status = 'ACTIVE' AND s.start_at >= b."from" AND s.end_at < b."to"
          AND o.status = 'PAID' AND os.status = 'ACTIVE'
      ), support AS (
        SELECT r.type, count(*)::int AS count
        FROM support_requests r CROSS JOIN bounds b
        WHERE r.created_at >= b."from" AND r.created_at < b."to" GROUP BY r.type
      )
      SELECT b.*, totals.received::text, totals.refunded::text,
        (totals.received - totals.refunded)::text AS revenue,
        seats.sold AS "soldSeats", seats.refunded AS "refundedSeats",
        show_seats.capacity, show_seats.occupied AS "occupiedSeats",
        admissions.eligible AS "expiredAdmissionSeats", admissions.absent AS "noShowSeats",
        sold.orders AS "paidOrders", sold.combos AS "comboOrders", sold.vouchers,
        COALESCE((SELECT jsonb_object_agg(type, count) FROM support), '{}'::jsonb) AS "supportByType"
      FROM bounds b CROSS JOIN totals CROSS JOIN sold CROSS JOIN seats CROSS JOIN show_seats CROSS JOIN admissions
    `;
    const ratio = (part: number, total: number) => (total ? part / total : 0);
    return {
      item: {
        ...row,
        occupancyRate: ratio(row.occupiedSeats, row.capacity),
        refundRate: ratio(row.refundedSeats, row.soldSeats),
        noShowRate: ratio(row.noShowSeats, row.expiredAdmissionSeats),
        comboRate: ratio(row.comboOrders, row.paidOrders),
      },
    };
  }
}
