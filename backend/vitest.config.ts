import { defineConfig } from 'vitest/config';

export default defineConfig({
  test: {
    include: ['test/**/*.test.ts'],
    globalSetup: ['./test/global-setup.ts'],
    // PGlite: one in-memory database per test file, so files run in parallel. Against a real
    // Postgres (TEST_DATABASE_URL) the files share one database and run one at a time.
    fileParallelism: !process.env.TEST_DATABASE_URL,
    testTimeout: 30_000,
    hookTimeout: 60_000,
  },
});
