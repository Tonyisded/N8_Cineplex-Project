import { ForbiddenException } from "@nestjs/common";
import { businessDate } from "../crawler/normalize.js";
import type { User } from "../generated/prisma/client.js";

export type AgeCheckUser = Pick<User, "role" | "cccdVerifiedAt" | "birthDate">;

export function birthDateIso(
  value: Date | string | null | undefined,
): string | null {
  if (!value) return null;
  if (typeof value === "string") {
    return /^\d{4}-\d{2}-\d{2}$/.test(value) ? value : value.slice(0, 10);
  }
  return value.toISOString().slice(0, 10);
}

export function ageOnDate(
  birthDateYmd: string,
  referenceDateYmd: string,
): number {
  const [by, bm, bd] = birthDateYmd.split("-").map(Number);
  const [cy, cm, cd] = referenceDateYmd.split("-").map(Number);
  let age = cy - by;
  if (cm < bm || (cm === bm && cd < bd)) age -= 1;
  return age;
}

export function ageInVietnam(birthDateYmd: string, now = new Date()): number {
  return ageOnDate(birthDateYmd, businessDate(now));
}

export function minimumAgeForRating(ageRating: string): number | null {
  const match = /^T(\d+)$/.exec(ageRating.trim().toUpperCase());
  return match ? Number(match[1]) : null;
}

export function movieRequiresCccd(ageRating: string): boolean {
  return ageRating.trim().toUpperCase() !== "P";
}

export function assertBookingAgeEligibility(
  user: AgeCheckUser,
  movieAgeRating: string,
  now: Date,
): void {
  if (user.role !== "CUSTOMER") return;
  const rating = movieAgeRating.trim().toUpperCase();
  if (!movieRequiresCccd(rating)) return;

  const dob = birthDateIso(user.birthDate);
  if (!user.cccdVerifiedAt || !dob) {
    throw new ForbiddenException({
      code: "CCCD_NOT_VERIFIED",
      message:
        "Vui lòng xác thực độ tuổi bằng CCCD gắn chip trước khi đặt phim này.",
    });
  }

  const requiredAge = minimumAgeForRating(rating);
  if (requiredAge === null) return;

  const currentAge = ageInVietnam(dob, now);
  if (currentAge < requiredAge) {
    throw new ForbiddenException({
      code: "AGE_RESTRICTED",
      message: `Phim phân loại ${rating} dành cho khán giả từ đủ ${requiredAge} tuổi. Độ tuổi hiện tại của bạn là ${currentAge} tuổi.`,
      requiredAge,
      currentAge,
      ageRating: rating,
    });
  }
}
