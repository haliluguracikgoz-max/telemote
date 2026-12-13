# Telemote API image. Build context: backend/ (`railway up` from backend/, or a Railway service
# with root directory /backend). Every COPY'd path must be allowed by backend/.dockerignore.

# ---- build: install all dependencies, bundle src/ into dist/ -------------------------------
FROM node:22-slim AS build
ENV PNPM_HOME=/pnpm
ENV PATH=$PNPM_HOME:$PATH
ENV COREPACK_ENABLE_DOWNLOAD_PROMPT=0
RUN corepack enable
WORKDIR /app
COPY package.json pnpm-lock.yaml pnpm-workspace.yaml .pnpmfile.cjs ./
RUN pnpm install --frozen-lockfile
COPY tsconfig.json tsup.config.ts ./
COPY src src
RUN pnpm build

# ---- runtime: production dependencies, the bundle and the SQL migrations -------------------
FROM node:22-slim
ENV PNPM_HOME=/pnpm
ENV PATH=$PNPM_HOME:$PATH
ENV COREPACK_ENABLE_DOWNLOAD_PROMPT=0
RUN corepack enable
WORKDIR /app
COPY package.json pnpm-lock.yaml pnpm-workspace.yaml .pnpmfile.cjs ./
RUN pnpm install --frozen-lockfile --prod
COPY --from=build /app/dist dist
COPY drizzle drizzle
ENV NODE_ENV=production
USER node
EXPOSE 3000
# Railway: pre-deploy command `node dist/migrate.js`, healthcheck path /health (see README).
CMD ["node", "dist/server.js"]
