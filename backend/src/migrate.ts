/**
 * Applies pending SQL migrations from backend/drizzle. Runs as Railway's pre-deploy command
 * (`node dist/migrate.js`, see railway.json) and locally via `pnpm migrate:dev`.
 * Reads only DATABASE_URL, so it never needs the application secrets.
 */
import { fileURLToPath } from 'node:url';

import { drizzle } from 'drizzle-orm/node-postgres';
import { migrate } from 'drizzle-orm/node-postgres/migrator';

import { createPool } from './db';

const databaseUrl = process.env.DATABASE_URL;
if (!databaseUrl) {
  console.error('DATABASE_URL is required to run migrations');
  process.exit(1);
}

// Works from both src/ (tsx) and dist/ (bundled): the folder sits next to them.
const migrationsFolder = fileURLToPath(new URL('../drizzle', import.meta.url));

const pool = createPool(databaseUrl, 2);
try {
  await migrate(drizzle(pool), { migrationsFolder });
  console.log('migrations applied');
} catch (err) {
  // The driver error message never contains row data; parameters are not printed.
  console.error('migration failed:', err instanceof Error ? err.message : String(err));
  process.exitCode = 1;
} finally {
  await pool.end();
}
