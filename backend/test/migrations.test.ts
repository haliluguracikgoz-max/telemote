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
});
