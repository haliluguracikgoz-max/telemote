import type { FastifyBaseLogger } from 'fastify';

import type { Config } from './config';
import type { Db } from './db';
import type { Mailer } from './email/mailer';
import type { Secrets } from './lib/crypto';
import type { RemoteConfigService } from './services/remote-config';
import type { RevenueCatDeletions } from './services/revenuecat-deletions';
import type { SupportMail } from './services/support-mail';

export type Clock = () => Date;

/** Everything services need. Built once in buildApp (once per test in tests). */
export interface Ctx {
  db: Db;
  config: Config;
  secrets: Secrets;
  now: Clock;
  mailer: Mailer;
  remoteConfig: RemoteConfigService;
  /** Forwarding of support mail; null without RESEND_API_KEY or SUPPORT_FORWARD_TO. */
  supportMail: SupportMail | null;
  /** RevenueCat customer deletion for deleted accounts (calls nothing until configured). */
  revenuecatDeletions: RevenueCatDeletions;
  log: FastifyBaseLogger;
}
