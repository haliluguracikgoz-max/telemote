CREATE TABLE "forwarded_emails" (
	"email_id" text PRIMARY KEY NOT NULL,
	"forward_id" text,
	"forwarded_at" timestamp with time zone NOT NULL
);
--> statement-breakpoint
CREATE INDEX "forwarded_emails_forwarded_idx" ON "forwarded_emails" USING btree ("forwarded_at");