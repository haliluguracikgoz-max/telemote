/**
 * Default: nothing to do (every test file opens its own in-memory PGlite and migrates it).
 *
 * With TEST_DATABASE_URL (a disposable real Postgres; its database name must contain "test"),
 * the database is wiped once per run and every migration is applied, so the same suite also
 * checks the migrations against the server Railway runs.
 */
import { fileURLToPath } from 'node:url';

import { drizzle } from 'drizzle-orm/node-postgres';
import { migrate } from 'drizzle-orm/node-postgres/migrator';
import pg from 'pg';

export default async function setup(): Promise<void> {
  const url = process.env.TEST_DATABASE_URL;
  if (!url) return;
  const dbName = new URL(url).pathname.slice(1);
  if (!/test/i.test(dbName)) {
    throw new Error(`TEST_DATABASE_URL database name must contain "test" (got "${dbName}")`);
  }
  const pool = new pg.Pool({ connectionString: url, max: 1 });
  try {
    await pool.query('drop schema if exists public cascade; create schema public;');
    await pool.query('drop schema if exists drizzle cascade;');
    const migrationsFolder = fileURLToPath(new URL('../drizzle', import.meta.url));
    await migrate(drizzle(pool), { migrationsFolder });
  } finally {
    await pool.end();
  }
}
