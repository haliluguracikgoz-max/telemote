CREATE TABLE "analytics_events" (
	"id" bigint PRIMARY KEY GENERATED ALWAYS AS IDENTITY (sequence name "analytics_events_id_seq" INCREMENT BY 1 MINVALUE 1 MAXVALUE 9223372036854775807 START WITH 1 CACHE 1),
	"name" text NOT NULL,
	"occurred_at" timestamp with time zone NOT NULL,
	"received_at" timestamp with time zone NOT NULL,
	"platform" text NOT NULL,
	"app_version" text NOT NULL,
	"build" text,
	"os_version" text,
	"locale" text,
	"environment" text,
	"properties" jsonb NOT NULL
);
--> statement-breakpoint
CREATE TABLE "diagnostic_reports" (
	"id" bigint PRIMARY KEY GENERATED ALWAYS AS IDENTITY (sequence name "diagnostic_reports_id_seq" INCREMENT BY 1 MINVALUE 1 MAXVALUE 9223372036854775807 START WITH 1 CACHE 1),
	"kind" text NOT NULL,
	"received_at" timestamp with time zone NOT NULL,
	"platform" text NOT NULL,
	"app_version" text NOT NULL,
	"build" text,
	"os_version" text,
	"environment" text,
	"payload" jsonb NOT NULL
);
--> statement-breakpoint
CREATE INDEX "analytics_events_received_idx" ON "analytics_events" USING btree ("received_at");--> statement-breakpoint
CREATE INDEX "analytics_events_name_idx" ON "analytics_events" USING btree ("name","occurred_at");--> statement-breakpoint
CREATE INDEX "diagnostic_reports_received_idx" ON "diagnostic_reports" USING btree ("received_at");