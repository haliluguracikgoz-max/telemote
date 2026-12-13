CREATE TABLE "revenuecat_deletions" (
	"app_user_id" text PRIMARY KEY NOT NULL,
	"created_at" timestamp with time zone NOT NULL,
	"attempts" integer DEFAULT 0 NOT NULL,
	"next_attempt_at" timestamp with time zone NOT NULL,
	"last_error" text,
	CONSTRAINT "revenuecat_deletions_attempts_check" CHECK (attempts >= 0)
);
--> statement-breakpoint
ALTER TABLE "login_codes" ADD COLUMN "purpose" text DEFAULT 'login' NOT NULL;--> statement-breakpoint
CREATE INDEX "revenuecat_deletions_next_idx" ON "revenuecat_deletions" USING btree ("next_attempt_at");--> statement-breakpoint
ALTER TABLE "login_codes" ADD CONSTRAINT "login_codes_purpose_check" CHECK (purpose in ('login', 'delete_account'));