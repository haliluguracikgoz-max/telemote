// The account deletion form (content block { form: 'deletion' }): email address, then the code
// that we email, then deleted. Without JavaScript the block only says how to delete the account
// in the app: the form steps stay hidden until src/delete-account.js shows them. The messages
// the script can show wait in a <template>; the script copies one and fills its slots with
// textContent, because the CSP requires Trusted Types and no script ever writes HTML. Button
// labels sit in a <span>: in a flex button, the spaces around a no-break word would collapse.

import { site } from '../../site.config.mjs';
import { html, raw } from '../lib/html.mjs';
import { inline, withValues } from '../lib/i18n.mjs';
import { icon } from './visuals.mjs';

/** The messages of the form by key (content `form.messages`), each an error or a notice. */
export const DELETION_MESSAGES = {
  resent: 'info',
  resendWait: 'info',
  invalidEmail: 'error',
  noCode: 'error',
  invalidCode: 'error',
  lastAttempt: 'error',
  codeExpired: 'error',
  tooManyAttempts: 'error',
  rateLimited: 'error',
  emailUnavailable: 'error',
  network: 'error',
  generic: 'error',
};

/** The block. `{address}` (the address typed) and `{when}` (a wait) are slots the script fills. */
export function deletionForm(ctx) {
  const f = ctx.content.pages.deleteAccount.form;
  const slots = withValues(ctx, {
    address: raw('<bdi data-slot="address"></bdi>'),
    when: raw('<span data-slot="when"></span>'),
  });
  const t = (text) => inline(text, slots);
  return html`<div class="deletion" data-deletion data-api="${site.apiOrigin}" data-locale="${ctx.lang}" data-date-locale="${ctx.content.meta.dateLocale}">
<p class="deletion-fallback" data-fallback>${t(f.noScript)}</p>
<form class="deletion-step" data-step="email" method="post" novalidate hidden>
<label class="field-label" for="deletion-email">${t(f.emailLabel)}</label>
<input class="field" id="deletion-email" name="email" type="email" autocomplete="email" autocapitalize="none" spellcheck="false" maxlength="254" dir="ltr" required aria-describedby="deletion-email-message">
<div class="deletion-message" id="deletion-email-message" aria-live="polite"></div>
<button class="button" type="submit"><span>${t(f.send)}</span></button>
</form>
<form class="deletion-step" data-step="code" method="post" novalidate hidden>
<p id="deletion-sent">${t(f.sent)}</p>
<label class="field-label" for="deletion-code">${t(f.codeLabel)}</label>
<input class="field field-code" id="deletion-code" name="code" type="text" inputmode="numeric" autocomplete="one-time-code" maxlength="12" dir="ltr" required aria-describedby="deletion-sent deletion-code-message">
<div class="deletion-message" id="deletion-code-message" aria-live="polite"></div>
<p class="deletion-warning">${t(f.warning)}</p>
<button class="button button-danger" type="submit"><span>${t(f.confirm)}</span></button>
<p class="deletion-hint">${t(f.hint)}</p>
<p class="deletion-actions"><button class="link-button" type="button" data-action="resend"><span>${t(f.resend)}</span></button><button class="link-button" type="button" data-action="change"><span>${t(f.changeEmail)}</span></button></p>
</form>
<div class="deletion-step deletion-done" data-step="done" hidden>
<h3 class="deletion-done-title" tabindex="-1">${icon('check')}<span>${t(f.done)}</span></h3>
<p>${t(f.doneDetail)}</p>
</div>
<template data-messages>${Object.entries(DELETION_MESSAGES).map(
    ([key, tone]) => html`<p data-message="${key}" data-tone="${tone}">${t(f.messages[key])}</p>`,
  )}</template>
</div>`;
}
