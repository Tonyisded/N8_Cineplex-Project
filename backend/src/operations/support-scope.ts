import type { Prisma, Role, SupportType } from "../generated/prisma/client.js";

export const FINANCIAL_SUPPORT_TYPES: SupportType[] = [
  "REFUND",
  "PAYMENT_NO_TICKET",
];

export const isFinancialSupportType = (type: SupportType) =>
  type === "REFUND" || type === "PAYMENT_NO_TICKET";

export function supportScopeForRole(
  userId: string,
  role: Role,
): Prisma.SupportRequestWhereInput {
  if (role === "CUSTOMER") return { order: { userId } };
  if (role === "STAFF") return { type: { not: "SERVICE_FEEDBACK" } };
  return {
    OR: [{ adminQueue: true }, { type: { in: FINANCIAL_SUPPORT_TYPES } }],
  };
}
