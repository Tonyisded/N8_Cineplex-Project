ALTER TABLE "movies"
  ADD COLUMN "rating_score" DECIMAL(3,1),
  ADD COLUMN "rating_count" INTEGER,
  ADD COLUMN "verified_rating_count" INTEGER,
  ADD COLUMN "rating_source" TEXT,
  ADD COLUMN "rating_source_url" TEXT,
  ADD COLUMN "rating_tags" JSONB,
  ADD COLUMN "reviews_json" JSONB,
  ADD COLUMN "reviews_synced_at" TIMESTAMPTZ(3);
