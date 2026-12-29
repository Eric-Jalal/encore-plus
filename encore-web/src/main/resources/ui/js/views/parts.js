// SPDX-FileCopyrightText: 2026 Sveriges Television AB
//
// SPDX-License-Identifier: EUPL-1.2

import { h } from '../dom.js';
import { STATUS_LABELS } from '../format.js';

// A card with a heading, which also names it for screen readers.
export function card(title, content, extra) {
  return h('section', { class: 'card', 'aria-label': title },
    h('div', { class: 'card-head' }, h('h2', null, title), extra),
    content,
  );
}

// Each column is [heading] or [heading, class]; the class goes on the heading, the rows set their own.
export function dataTable(columns, rows) {
  return h('table', { class: 'data' },
    h('thead', null, h('tr', null, columns.map(([label, className]) => h('th', { scope: 'col', class: className }, label)))),
    h('tbody', null, rows),
  );
}

export function statusBadge(status) {
  return h('span', { class: 'badge', dataset: { status } }, STATUS_LABELS[status] ?? status);
}

export function progressBar(job, large) {
  const value = Math.max(0, Math.min(100, Number(job.progress) || 0));
  return h('div', { class: large ? 'progress large' : 'progress', dataset: { status: job.status } },
    h('div', {
      class: 'track', role: 'progressbar', 'aria-valuemin': '0', 'aria-valuemax': '100', 'aria-valuenow': String(value),
      'aria-label': `${job.baseName ?? 'Job'} progress`,
    }, h('div', { class: 'bar', style: `width: ${value}%` })),
    h('span', { class: 'pct' }, `${value}%`),
  );
}
