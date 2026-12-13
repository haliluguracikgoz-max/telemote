import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

import { PGlite } from '@electric-sql/pglite';
import { describe, expect, it } from 'vitest';

const MIGRATIONS = fileURLToPath(new URL('../drizzle', import.meta.url));
const migration = (file: string) => readFileSync(`${MIGRATIONS}/${file}`, 'utf8');

describe('SQL migrations', () => {
  it('0001_free_window gives existing accounts a window from created_at, then requires both columns', async () => {
    const db = new PGlite();
    try {
      await db.exec(migration('0000_init.sql'));
      await db.exec(`insert into users (email, created_at) values ('old@example.com', '2026-12-01T08:00:00Z')`);
      await db.exec(migration('0001_free_window.sql'));

      const { rows } = await db.query<{ first_login_at: Date; trial_ends_at: Date }>(
        'select first_login_at, trial_ends_at from users',
      );
      expect(rows).toHaveLength(1);
      expect(new Date(rows[0]!.first_login_at).toISOString()).toBe('2026-12-01T08:00:00.000Z');
      expect(new Date(rows[0]!.trial_ends_at).toISOString()).toBe('2026-12-02T08:00:00.000Z');

      await expect(db.exec(`insert into users (email) values ('new@example.com')`)).rejects.toThrow(
        /null value/,
      );
    } finally {
      await db.close();
    }
  });

  it('0003_account_deletion keeps existing codes as sign-in codes and allows only the two purposes', async () => {
    const db = new PGlite();
    const insertCode = (purpose?: string) =>
      db.exec(
        `insert into login_codes (id, email_hash, code_hash, ip_hash, locale, created_at, expires_at${purpose ? ', purpose' : ''})
         values (gen_random_uuid(), 'e', 'c', 'i', 'en', now(), now()${purpose ? `, '${purpose}'` : ''})`,
      );
    try {
      for (const file of ['0000_init.sql', '0001_free_window.sql', '0002_forwarded_emails.sql']) {
        await db.exec(migration(file));
      }
      await insertCode();
      await db.exec(migration('0003_account_deletion.sql'));

      const { rows } = await db.query<{ purpose: string }>('select purpose from login_codes');
      expect(rows).toEqual([{ purpose: 'login' }]);
      await insertCode('delete_account');
      await expect(insertCode('reset_password')).rejects.toThrow(/login_codes_purpose_check/);
      await db.exec(
        `insert into revenuecat_deletions (app_user_id, created_at, next_attempt_at) values ('u1', now(), now())`,
      );
      await expect(
        db.exec(
          `insert into revenuecat_deletions (app_user_id, created_at, next_attempt_at, attempts) values ('u2', now(), now(), -1)`,
        ),
      ).rejects.toThrow(/revenuecat_deletions_attempts_check/);
    } finally {
      await db.close();
    }
  });

  it('0004_deleted_account_markers holds only a unique hash and two times', async () => {
    const db = new PGlite();
    try {
      for (const file of [
        '0000_init.sql',
        '0001_free_window.sql',
        '0002_forwarded_emails.sql',
        '0003_account_deletion.sql',
        '0004_deleted_account_markers.sql',
      ]) {
        await db.exec(migration(file));
      }
      const { rows } = await db.query<{ column_name: string; is_nullable: string }>(
        `select column_name, is_nullable from information_schema.columns
         where table_name = 'deleted_account_markers' order by column_name`,
      );
      expect(rows).toEqual([
        { column_name: 'email_hash', is_nullable: 'NO' },
        { column_name: 'expires_at', is_nullable: 'NO' },
        { column_name: 'trial_ends_at', is_nullable: 'NO' },
      ]);
      const insert = () =>
        db.exec(
          `insert into deleted_account_markers (email_hash, trial_ends_at, expires_at) values ('h', now(), now())`,
        );
      await insert();
      await expect(insert()).rejects.toThrow(/deleted_account_markers_pkey/);
    } finally {
      await db.close();
    }
  });

  it('0005_analytics_and_diagnostics stores no user, session, IP or device identifier', async () => {
    const db = new PGlite();
    try {
      for (const file of [
        '0000_init.sql',
        '0001_free_window.sql',
        '0002_forwarded_emails.sql',
        '0003_account_deletion.sql',
        '0004_deleted_account_markers.sql',
        '0005_analytics_and_diagnostics.sql',
      ]) {
        await db.exec(migration(file));
      }
      const columns = async (table: string) =>
        (
          await db.query<{ column_name: string; is_nullable: string }>(
            `select column_name, is_nullable from information_schema.columns
             where table_name = $1 order by column_name`,
            [table],
          )
        ).rows.map((r) => `${r.column_name}${r.is_nullable === 'NO' ? '' : '?'}`);
      expect(await columns('analytics_events')).toEqual([
        'app_version',
        'build?',
        'environment?',
        'id',
        'locale?',
        'name',
        'occurred_at',
        'os_version?',
        'platform',
        'properties',
        'received_at',
      ]);
      expect(await columns('diagnostic_reports')).toEqual([
        'app_version',
        'build?',
        'environment?',
        'id',
        'kind',
        'os_version?',
        'payload',
        'platform',
        'received_at',
      ]);
      // Ids come from the database only.
      await db.exec(
        `insert into analytics_events (name, occurred_at, received_at, platform, app_version, properties)
         values ('a', now(), now(), 'ios', '1', '{}'), ('b', now(), now(), 'ios', '1', '{}')`,
      );
      const { rows } = await db.query<{ id: number }>('select id from analytics_events order by id');
      expect(rows.map((r) => Number(r.id))).toEqual([1, 2]);
      await expect(
        db.exec(
          `insert into diagnostic_reports (id, kind, received_at, platform, app_version, payload)
           values (7, 'metrickit_metric', now(), 'ios', '1', '{}')`,
        ),
      ).rejects.toThrow(/non-DEFAULT value into column "id"/);
    } finally {
      await db.close();
    }
  });
});
