import type { FastifyBaseLogger } from 'fastify';

import type { Config } from './config';
import type { Db } from './db';
import type { Mailer } from './email/mailer';
import type { Secrets } from './lib/crypto';
import type { RemoteConfigService } from './services/remote-config';

export type Clock = () => Date;

/** Everything services need. Built once in buildApp (once per test in tests). */
export interface Ctx {
  db: Db;
  config: Config;
  secrets: Secrets;
  now: Clock;
  mailer: Mailer;
  remoteConfig: RemoteConfigService;
  log: FastifyBaseLogger;
}
