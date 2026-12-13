// Rich text from the content files: answers, legal sections and notes are lists of blocks.
//   'text'                       -> paragraph
//   { h3: 'text' }               -> sub-heading
//   { list: ['text', ...] }      -> bulleted list
//   { steps: ['text', ...] }     -> numbered steps
//   { table: { head, rows } }    -> table (scrolls sideways on narrow screens)
//   { form: 'deletion' }         -> the account deletion form (templates/deletion.mjs)

import { html } from '../lib/html.mjs';
import { inline, plain } from '../lib/i18n.mjs';
import { deletionForm } from './deletion.mjs';

const asList = (value) => (Array.isArray(value) ? value : [value]);

function block(item, ctx, { label }) {
  if (typeof item === 'string') return html`<p>${inline(item, ctx)}</p>`;
  if (item.h3) return html`<h3>${inline(item.h3, ctx)}</h3>`;
  if (item.list) return html`<ul class="list">${item.list.map((li) => html`<li>${inline(li, ctx)}</li>`)}</ul>`;
  if (item.steps) {
    return html`<ol class="steps" role="list">${item.steps.map((li) => html`<li>${inline(li, ctx)}</li>`)}</ol>`;
  }
  if (item.table) {
    const { head, rows } = item.table;
    return html`<div class="table-wrap" role="region" aria-label="${label}" tabindex="0"><table>
<thead><tr>${head.map((cell) => html`<th scope="col">${inline(cell, ctx)}</th>`)}</tr></thead>
<tbody>${rows.map(
      (row) => html`<tr>${row.map((cell, i) => (i === 0 ? html`<th scope="row">${inline(cell, ctx)}</th>` : html`<td>${inline(cell, ctx)}</td>`))}</tr>`,
    )}</tbody>
</table></div>`;
  }
  if (item.form === 'deletion') return deletionForm(ctx);
  throw new Error(`Unknown block ${JSON.stringify(item)}`);
}

/** Renders a string or a list of blocks. `label` names tables for assistive technology. */
export function blocks(value, ctx, { label = '' } = {}) {
  return html`${asList(value).map((item) => block(item, ctx, { label }))}`;
}

/** Plain text of blocks (for JSON-LD answers). */
export function blocksText(value, ctx) {
  return asList(value)
    .map((item) => {
      if (typeof item === 'string') return plain(item, ctx);
      if (item.h3) return plain(item.h3, ctx);
      if (item.list) return item.list.map((li) => plain(li, ctx)).join(' ');
      if (item.steps) return item.steps.map((li, i) => `${i + 1}. ${plain(li, ctx)}`).join(' ');
      if (item.table) return item.table.rows.map((row) => row.map((cell) => plain(cell, ctx)).join(', ')).join('. ');
      return '';
    })
    .join(' ');
}
