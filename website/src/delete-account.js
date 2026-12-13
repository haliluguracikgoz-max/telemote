// Telemote website: the account deletion form (email address, then the emailed code, then
// deleted). It talks only to the two account deletion endpoints of our API (docs/API.md,
// "Account deletion on the web"), sends no cookies and stores nothing. It never writes HTML (the
// CSP requires Trusted Types): it shows the steps, copies messages from the page's <template>
// and fills their slots with textContent. Without it the page says how to delete in the app.

(() => {
  const root = document.querySelector('[data-deletion]');
  if (!root || typeof fetch !== 'function') return;

  const api = root.getAttribute('data-api');
  const locale = root.getAttribute('data-locale');
  const dateLocale = root.getAttribute('data-date-locale');
  const fallback = root.querySelector('[data-fallback]');
  const emailForm = root.querySelector('[data-step="email"]');
  const codeForm = root.querySelector('[data-step="code"]');
  const done = root.querySelector('[data-step="done"]');
  const messages = root.querySelector('template[data-messages]');
  if (!api || !fallback || !emailForm || !codeForm || !done || !messages) return;

  const emailInput = emailForm.querySelector('input[name="email"]');
  const codeInput = codeForm.querySelector('input[name="code"]');
  const sentTo = codeForm.querySelector('[data-slot="address"]');
  const resendButton = codeForm.querySelector('[data-action="resend"]');
  const changeButton = codeForm.querySelector('[data-action="change"]');
  const doneTitle = done.querySelector('[tabindex="-1"]');
  if (!emailInput || !codeInput || !sentTo || !resendButton || !changeButton || !doneTitle) return;

  const EMAIL = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;
  /** Errors about what was typed: the field is marked invalid and gets the focus. */
  const FIELD_ERRORS = new Set(['invalidEmail', 'noCode', 'invalidCode', 'lastAttempt']);
  const TIMEOUT_MS = 20000;

  let email = '';
  let codeLength = 6;
  let resendAt = 0;
  let busy = false;

  /** A whole number from the API, or the fallback when it is missing or out of range. */
  const whole = (value, min, max, fallbackValue) =>
    Number.isInteger(value) && value >= min && value <= max ? value : fallbackValue;

  /** "in 45 seconds", "dans 5 minutes", "1 saat sonra"... in the page's language. */
  function inTime(seconds) {
    const s = Math.max(1, Math.ceil(seconds));
    const format = new Intl.RelativeTimeFormat(dateLocale || locale, { numeric: 'always' });
    if (s < 60) return format.format(s, 'second');
    if (s < 3600) return format.format(Math.ceil(s / 60), 'minute');
    return format.format(Math.ceil(s / 3600), 'hour');
  }

  /** Digits as typed, made ASCII (Arabic-Indic, Persian and full-width digits too), no spaces or dashes. */
  function normalizeCode(value) {
    return value
      .replace(/[\u0660-\u0669]/g, (d) => String(d.charCodeAt(0) - 0x0660))
      .replace(/[\u06f0-\u06f9]/g, (d) => String(d.charCodeAt(0) - 0x06f0))
      .replace(/[\uff10-\uff19]/g, (d) => String(d.charCodeAt(0) - 0xff10))
      .replace(/[\s\-\u2010-\u2015\u2212]/g, '');
  }

  const fieldOf = (form) => (form === emailForm ? emailInput : codeInput);

  function clear(form) {
    const region = form.querySelector('.deletion-message');
    if (region) region.replaceChildren();
    fieldOf(form).removeAttribute('aria-invalid');
  }

  /** Shows one message under the field of `form`, in place of the previous one. */
  function say(form, key, slots = {}) {
    const region = form.querySelector('.deletion-message');
    const source = messages.content.querySelector(`[data-message="${key}"]`);
    if (!region || !source) return;
    const message = source.cloneNode(true);
    for (const [name, value] of Object.entries(slots)) {
      const slot = message.querySelector(`[data-slot="${name}"]`);
      if (slot) slot.textContent = value;
    }
    region.replaceChildren(message);
    const field = fieldOf(form);
    if (FIELD_ERRORS.has(key)) {
      field.setAttribute('aria-invalid', 'true');
      field.focus();
      field.select();
    } else {
      field.removeAttribute('aria-invalid');
    }
  }

  function show(step) {
    emailForm.hidden = step !== emailForm;
    codeForm.hidden = step !== codeForm;
    done.hidden = step !== done;
  }

  /** POSTs JSON to the API. Resolves with the status, the body and the wait it asks for. */
  async function post(path, body) {
    const options = {
      method: 'POST',
      mode: 'cors',
      credentials: 'omit',
      referrerPolicy: 'no-referrer',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(body),
    };
    if (typeof AbortSignal !== 'undefined' && typeof AbortSignal.timeout === 'function') {
      options.signal = AbortSignal.timeout(TIMEOUT_MS);
    }
    const response = await fetch(api + path, options);
    let data = null;
    if (response.status !== 204) {
      try {
        data = await response.json();
      } catch {
        data = null;
      }
    }
    const error = data && typeof data.error === 'object' && data.error ? data.error : {};
    const details = error.details && typeof error.details === 'object' ? error.details : {};
    const header = Number(response.headers.get('Retry-After'));
    const retryAfter = whole(details.retryAfterSeconds, 1, 86400, Number.isFinite(header) && header > 0 ? header : 60);
    return { status: response.status, data: data || {}, code: error.code, details, retryAfter };
  }

  /** Runs one request at a time; the buttons of `form` say they are busy meanwhile. */
  async function run(form, task) {
    if (busy) return;
    busy = true;
    clear(form);
    const buttons = Array.from(form.querySelectorAll('button'));
    buttons.forEach((button) => button.setAttribute('aria-disabled', 'true'));
    form.setAttribute('aria-busy', 'true');
    try {
      await task();
    } finally {
      busy = false;
      buttons.forEach((button) => button.removeAttribute('aria-disabled'));
      form.removeAttribute('aria-busy');
    }
  }

  function showCodeStep() {
    sentTo.textContent = email;
    codeInput.value = '';
    clear(emailForm);
    clear(codeForm);
    show(codeForm);
    codeInput.focus();
  }

  /** Asks for a code: for the address typed, or `again` for the same address. */
  async function start(again) {
    const form = again ? codeForm : emailForm;
    const address = again ? email : emailInput.value.trim();
    if (!again && (address.length > 254 || !EMAIL.test(address))) {
      say(emailForm, 'invalidEmail');
      return;
    }
    if (Date.now() < resendAt && address.toLowerCase() === email.toLowerCase()) {
      // A code for this address went out a moment ago and still works.
      if (again) say(codeForm, 'resendWait', { when: inTime((resendAt - Date.now()) / 1000) });
      else showCodeStep();
      return;
    }
    let result;
    try {
      result = await post('/v1/account/deletion/start', { email: address, locale });
    } catch {
      say(form, 'network');
      return;
    }
    if (result.status === 202) {
      email = address;
      codeLength = whole(result.data.codeLength, 4, 12, 6);
      resendAt = Date.now() + whole(result.data.resendAfterSeconds, 0, 3600, 60) * 1000;
      showCodeStep();
      if (again) say(codeForm, 'resent');
      return;
    }
    if (result.code === 'invalid_email') {
      show(emailForm);
      say(emailForm, 'invalidEmail');
    } else if (result.code === 'rate_limited') {
      if (again) resendAt = Math.max(resendAt, Date.now() + result.retryAfter * 1000);
      say(form, 'rateLimited', { when: inTime(result.retryAfter) });
    } else if (result.code === 'email_unavailable') {
      say(form, 'emailUnavailable');
    } else {
      say(form, 'generic');
    }
  }

  /** Confirms the deletion with the code typed. */
  async function confirm() {
    const code = normalizeCode(codeInput.value);
    if (code.length !== codeLength || !/^[0-9]+$/.test(code)) {
      say(codeForm, 'noCode');
      return;
    }
    let result;
    try {
      result = await post('/v1/account/deletion/confirm', { email, code });
    } catch {
      say(codeForm, 'network');
      return;
    }
    if (result.status === 204) {
      email = '';
      resendAt = 0;
      emailInput.value = '';
      codeInput.value = '';
      sentTo.textContent = '';
      show(done);
      doneTitle.focus();
      return;
    }
    if (result.code === 'invalid_code') {
      say(codeForm, result.details.attemptsRemaining === 1 ? 'lastAttempt' : 'invalidCode');
    } else if (result.code === 'invalid_request') {
      say(codeForm, 'noCode');
    } else if (result.code === 'invalid_email') {
      show(emailForm);
      say(emailForm, 'invalidEmail');
    } else if (result.code === 'code_expired') {
      say(codeForm, 'codeExpired');
      resendButton.focus();
    } else if (result.code === 'too_many_attempts') {
      say(codeForm, 'tooManyAttempts');
      resendButton.focus();
    } else if (result.code === 'rate_limited') {
      say(codeForm, 'rateLimited', { when: inTime(result.retryAfter) });
    } else {
      say(codeForm, 'generic');
    }
  }

  emailForm.addEventListener('submit', (event) => {
    event.preventDefault();
    run(emailForm, () => start(false));
  });
  codeForm.addEventListener('submit', (event) => {
    event.preventDefault();
    run(codeForm, confirm);
  });
  resendButton.addEventListener('click', () => run(codeForm, () => start(true)));
  changeButton.addEventListener('click', () => {
    if (busy) return;
    clear(codeForm);
    show(emailForm);
    emailInput.focus();
  });

  fallback.hidden = true;
  show(emailForm);
})();
