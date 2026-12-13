CREATE TABLE "deleted_account_markers" (
	"email_hash" text PRIMARY KEY NOT NULL,
	"trial_ends_at" timestamp with time zone NOT NULL,
	"expires_at" timestamp with time zone NOT NULL
);
--> statement-breakpoint
CREATE INDEX "deleted_account_markers_expires_idx" ON "deleted_account_markers" USING btree ("expires_at");