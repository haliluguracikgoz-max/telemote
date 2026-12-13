import type { FetchLike } from '../src/services/revenuecat-deletions';

export interface RevenueCatCall {
  method: string;
  url: string;
  authorization: string | null;
}

/** A canned answer; `network` and `timeout` make the call throw like fetch does. */
export type RevenueCatAnswer =
  | { status: number; body?: unknown; headers?: Record<string, string> }
  | 'network'
  | 'timeout';

const NULL_BODY_STATUSES = new Set([101, 204, 205, 304]);

/**
 * Stands in for the RevenueCat REST API v2. Answers come from `answers` in order; when it is empty
 * a deletion succeeds with RevenueCat's documented 200 body.
 */
export class FakeRevenueCat {
  calls: RevenueCatCall[] = [];
  answers: RevenueCatAnswer[] = [];

  fetch: FetchLike = async (url, init) => {
    const headers = new Headers(init.headers);
    this.calls.push({ method: init.method ?? 'GET', url, authorization: headers.get('authorization') });
    const answer = this.answers.shift() ?? {
      status: 200,
      body: { object: 'customer', id: decodeURIComponent(url.split('/').at(-1) ?? ''), deleted_at: 1 },
    };
    if (answer === 'network') throw new TypeError('fetch failed');
    if (answer === 'timeout') {
      throw new DOMException('The operation was aborted due to timeout', 'TimeoutError');
    }
    const body =
      answer.body === undefined || NULL_BODY_STATUSES.has(answer.status) ? null : JSON.stringify(answer.body);
    return new Response(body, {
      status: answer.status,
      headers: { 'content-type': 'application/json', ...answer.headers },
    });
  };
}
