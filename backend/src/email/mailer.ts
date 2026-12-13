import { Resend } from 'resend';

import { redact } from '../lib/log';
import {
  renderAccountDeletionCodeEmail,
  renderLoginCodeEmail,
  type Locale,
  type RenderedEmail,
} from './templates';

export interface LoginCodeMessage {
  to: string;
  code: string;
  locale: Locale;
  expiresInMinutes: number;
  /** Stable per code row, so a retried request never sends the same code twice. */
  idempotencyKey: string;
}

/** Same fields as a sign-in code: the code that confirms an account deletion on the website. */
export type AccountDeletionCodeMessage = LoginCodeMessage;

export interface Mailer {
  /** False when RESEND_API_KEY is not configured. */
  readonly enabled: boolean;
  sendLoginCode(message: LoginCodeMessage): Promise<void>;
  sendAccountDeletionCode(message: AccountDeletionCodeMessage): Promise<void>;
}

/** The part of the Resend SDK the mailer uses (a fake in tests). */
export interface ResendEmailsClient {
  emails: {
    send(
      payload: { from: string; to: string[]; subject: string; text: string; html: string },
      options?: { idempotencyKey?: string },
    ): Promise<{ error: { name: string; message: string } | null }>;
  };
}

export class ResendMailer implements Mailer {
  readonly enabled = true;

  constructor(
    private readonly client: ResendEmailsClient,
    private readonly from: string,
    private readonly appName: string,
  ) {}

  static create(apiKey: string, from: string, appName: string): ResendMailer {
    return new ResendMailer(new Resend(apiKey) as unknown as ResendEmailsClient, from, appName);
  }

  async sendLoginCode(message: LoginCodeMessage): Promise<void> {
    await this.#send(message.to, renderLoginCodeEmail(this.#args(message)), `login-code/${message.idempotencyKey}`);
  }

  async sendAccountDeletionCode(message: AccountDeletionCodeMessage): Promise<void> {
    await this.#send(
      message.to,
      renderAccountDeletionCodeEmail(this.#args(message)),
      `account-deletion-code/${message.idempotencyKey}`,
    );
  }

  #args(message: LoginCodeMessage) {
    return {
      appName: this.appName,
      code: message.code,
      locale: message.locale,
      expiresInMinutes: message.expiresInMinutes,
    };
  }

  async #send(to: string, email: RenderedEmail, idempotencyKey: string): Promise<void> {
    const { error } = await this.client.emails.send(
      { from: this.from, to: [to], subject: email.subject, text: email.text, html: email.html },
      { idempotencyKey },
    );
    // Resend errors can quote an address (e.g. the test-sender restriction), so redact them.
    if (error) throw new Error(`resend: ${error.name}: ${redact(error.message)}`);
  }
}

/** Used when RESEND_API_KEY is not configured: email start answers 503 email_unavailable. */
export class DisabledMailer implements Mailer {
  readonly enabled = false;
  async sendLoginCode(): Promise<void> {
    throw new Error('email delivery is not configured (RESEND_API_KEY is missing)');
  }
  async sendAccountDeletionCode(): Promise<void> {
    throw new Error('email delivery is not configured (RESEND_API_KEY is missing)');
  }
}
