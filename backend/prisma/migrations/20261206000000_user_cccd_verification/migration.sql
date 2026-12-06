ALTER TABLE "users"
  ADD COLUMN "birth_date" DATE,
  ADD COLUMN "cccd_verified_at" TIMESTAMPTZ(3),
  ADD COLUMN "cccd_hash" TEXT;

CREATE UNIQUE INDEX "users_cccd_hash_key" ON "users"("cccd_hash");
