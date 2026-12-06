ALTER TABLE "tickets"
  ADD COLUMN "checked_in_by_id" UUID REFERENCES "users"("id") ON DELETE RESTRICT,
  ADD COLUMN "email_sent_count" INTEGER NOT NULL DEFAULT 0;
UPDATE "tickets" SET "email_sent_count" = 1 WHERE "email_sent_at" IS NOT NULL;

ALTER TABLE "users" ADD COLUMN "staff_session_version" INTEGER NOT NULL DEFAULT 0;

CREATE TYPE "SupportType" AS ENUM (
  'REFUND', 'PAYMENT_NO_TICKET', 'TICKET_EMAIL', 'VOUCHER',
  'ACCESSIBILITY', 'LOST_ITEM', 'SERVICE_FEEDBACK'
);
CREATE TYPE "SupportStatus" AS ENUM (
  'NEW', 'ASSIGNED', 'WAITING_CUSTOMER', 'ESCALATED', 'RESOLVED', 'CLOSED'
);
CREATE TABLE "support_requests" (
  "id" UUID PRIMARY KEY,
  "order_id" UUID NOT NULL REFERENCES "orders"("id") ON DELETE RESTRICT,
  "assignee_id" UUID REFERENCES "users"("id") ON DELETE RESTRICT,
  "payment_id" UUID REFERENCES "payments"("id") ON DELETE RESTRICT,
  "seat_code" TEXT,
  "type" "SupportType" NOT NULL,
  "status" "SupportStatus" NOT NULL DEFAULT 'NEW',
  "admin_queue" BOOLEAN NOT NULL DEFAULT false,
  "created_at" TIMESTAMPTZ(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
  "updated_at" TIMESTAMPTZ(3) NOT NULL
);
CREATE INDEX "support_requests_order_idx" ON "support_requests" ("order_id", "created_at");
CREATE INDEX "support_requests_status_idx" ON "support_requests" ("status", "created_at");
CREATE TABLE "support_messages" (
  "id" UUID PRIMARY KEY,
  "request_id" UUID NOT NULL REFERENCES "support_requests"("id") ON DELETE RESTRICT,
  "author_id" UUID REFERENCES "users"("id") ON DELETE RESTRICT,
  "author_role" "Role",
  "body" TEXT NOT NULL,
  "created_at" TIMESTAMPTZ(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
  "notice" TEXT,
  "delivery" JSONB NOT NULL DEFAULT '{}',
  "next_attempt_at" TIMESTAMPTZ(3),
  "lease_until" TIMESTAMPTZ(3)
);
CREATE INDEX "support_messages_request_idx" ON "support_messages" ("request_id", "created_at");
CREATE INDEX "support_messages_delivery_idx" ON "support_messages" ("next_attempt_at");

DO $$ DECLARE recipient RECORD; BEGIN
  FOR recipient IN
    SELECT DISTINCT acl.grantee FROM pg_class c
    CROSS JOIN LATERAL aclexplode(COALESCE(c.relacl, acldefault('r', c.relowner))) acl
    WHERE c.oid = 'public.orders'::regclass AND acl.privilege_type = 'INSERT'
  LOOP
    IF recipient.grantee <> 0 THEN
      EXECUTE format('GRANT SELECT, INSERT, UPDATE ON public.support_requests, public.support_messages TO %I', pg_get_userbyid(recipient.grantee));
    END IF;
  END LOOP;
END $$;
