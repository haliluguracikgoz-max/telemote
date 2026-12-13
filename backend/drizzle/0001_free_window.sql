-- Free window (ADR 0002). Hand-edited after drizzle-kit generate: accounts that already exist get
-- first_login_at = created_at and a 24-hour window from it before the columns become NOT NULL.
ALTER TABLE "users" ADD COLUMN "first_login_at" timestamp with time zone;--> statement-breakpoint
ALTER TABLE "users" ADD COLUMN "trial_ends_at" timestamp with time zone;--> statement-breakpoint
UPDATE "users" SET "first_login_at" = "created_at", "trial_ends_at" = "created_at" + interval '24 hours';--> statement-breakpoint
ALTER TABLE "users" ALTER COLUMN "first_login_at" SET NOT NULL;--> statement-breakpoint
ALTER TABLE "users" ALTER COLUMN "trial_ends_at" SET NOT NULL;
