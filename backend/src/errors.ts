import type { FastifyError, FastifyInstance } from 'fastify';
import { ZodError } from 'zod';

/** Stable error codes (docs/API.md). Clients show localized text chosen by `code`. */
export type ErrorCode =
  | 'invalid_request'
  | 'invalid_email'
  | 'invalid_code'
  | 'code_expired'
  | 'too_many_attempts'
  | 'invalid_refresh_token'
  | 'unauthorized'
  | 'not_found'
  | 'rate_limited'
  | 'email_unavailable'
  | 'service_unavailable'
  | 'internal_error';

export interface ErrorBody {
  error: { code: ErrorCode; message: string; details?: Record<string, unknown> };
}

/** An error that maps 1:1 to an API error response. */
export class AppError extends Error {
  constructor(
    readonly statusCode: number,
    readonly code: ErrorCode,
    message: string,
    readonly details?: Record<string, unknown>,
  ) {
    super(message);
    this.name = 'AppError';
  }
}

export const unauthorized = () =>
  new AppError(401, 'unauthorized', 'Missing, invalid or expired access token');
export const invalidRequest = (message = 'Invalid request') =>
  new AppError(400, 'invalid_request', message);
export const serviceUnavailable = (what: string) =>
  new AppError(503, 'service_unavailable', `${what} is not available`);
export const rateLimited = (message: string, retryAfterSeconds: number) =>
  new AppError(429, 'rate_limited', message, {
    retryAfterSeconds: Math.max(1, Math.ceil(retryAfterSeconds)),
  });

export function errorBody(
  code: ErrorCode,
  message: string,
  details?: Record<string, unknown>,
): ErrorBody {
  return { error: details ? { code, message, details } : { code, message } };
}

export function registerErrorHandler(app: FastifyInstance): void {
  app.setNotFoundHandler((_request, reply) => {
    void reply.code(404).send(errorBody('not_found', 'Route not found'));
  });

  app.setErrorHandler((err: FastifyError | AppError | ZodError, request, reply) => {
    if (err instanceof AppError) {
      const retryAfter = err.details?.retryAfterSeconds;
      if (err.statusCode === 429 && typeof retryAfter === 'number') {
        void reply.header('retry-after', String(retryAfter));
      }
      return reply.code(err.statusCode).send(errorBody(err.code, err.message, err.details));
    }
    if (err instanceof ZodError) {
      const issues = err.issues.slice(0, 20).map((i) => ({
        path: i.path.join('.'),
        message: i.message,
      }));
      return reply.code(400).send(errorBody('invalid_request', 'Invalid request', { issues }));
    }
    const status = 'statusCode' in err && typeof err.statusCode === 'number' ? err.statusCode : 500;
    if (status === 429) {
      return reply.code(429).send(errorBody('rate_limited', 'Too many requests'));
    }
    if (status >= 400 && status < 500) {
      // Fastify-level client errors: malformed JSON, body too large, bad content type...
      return reply.code(status).send(errorBody('invalid_request', err.message));
    }
    request.log.error({ err }, 'unhandled error');
    return reply.code(500).send(errorBody('internal_error', 'Internal server error'));
  });
}
