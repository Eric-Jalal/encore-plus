// SPDX-FileCopyrightText: 2026 Eric Jalal
//
// SPDX-License-Identifier: EUPL-1.2

import { api } from '../api.js';
import { h, replace } from '../dom.js';
import { formatTime } from '../format.js';

const LABELS = { OK: 'OK', WARN: 'Warning', FAIL: 'Problem' };
const NOTICE = { OK: 'notice', WARN: 'notice warn', FAIL: 'notice danger' };

function summary(report) {
  const count = (n, word) => `${n} ${word}${n === 1 ? '' : 's'}`;
  if (report.problems > 0) {
    const warnings = report.warnings > 0 ? ` and ${count(report.warnings, 'warning')}` : '';
    return `${count(report.problems, 'problem')}${warnings}. Jobs that need what is missing will fail until the problems are fixed.`;
  }
  if (report.warnings > 0) return `No problems, ${count(report.warnings, 'warning')}.`;
  return 'Everything Encore needs is in place.';
}

function checkRow(check) {
  return h('tr', null,
    h('td', { class: 'nowrap' }, h('span', { class: 'badge', dataset: { check: check.status } }, LABELS[check.status] ?? check.status)),
    h('th', { scope: 'row', class: 'check-name' }, check.name),
    h('td', null,
      h('div', { class: 'check-detail' }, check.detail),
      check.hint ? h('div', { class: 'hint' }, check.hint) : null,
    ),
  );
}

function groups(report) {
  const byGroup = new Map();
  for (const check of report.checks) {
    if (!byGroup.has(check.group)) byGroup.set(check.group, []);
    byGroup.get(check.group).push(check);
  }
  return [...byGroup].map(([group, checks]) => h('section', { class: 'card', 'aria-label': group },
    h('div', { class: 'card-head' }, h('h2', null, group)),
    h('div', { class: 'card-body flush' },
      h('div', { class: 'table-wrap' }, h('table', { class: 'data checks' }, h('tbody', null, checks.map(checkRow)))),
    ),
  ));
}

export function renderHealth(view, ctx) {
  ctx.setTitle('Health');
  let controller = null;

  const again = h('button', { class: 'btn', type: 'button', onclick: () => load() }, 'Check again');
  const body = h('div');

  replace(view,
    h('div', { class: 'page-head' },
      h('div', null,
        h('h1', { tabindex: '-1' }, 'Health'),
        h('div', { class: 'page-sub' },
          'The checks of ', h('code', null, 'java -jar encore-web.jar doctor'),
          ', run on this server: programs, profiles, the FFmpeg build, Redis, storage and sign-in.'),
      ),
      h('div', { class: 'actions' }, again),
    ),
    body,
  );

  async function load() {
    controller?.abort();
    controller = new AbortController();
    again.disabled = true;
    replace(body, h('div', { class: 'card empty', role: 'status' }, 'Running the checks. This takes a few seconds…'));
    try {
      const report = await api.doctor(controller.signal);
      replace(body,
        h('div', { class: NOTICE[report.status] ?? 'notice', role: report.status === 'FAIL' ? 'alert' : 'status' },
          h('div', null,
            h('strong', null, summary(report)),
            h('span', { class: 'hint' },
              `Checked ${formatTime(new Date(report.checkedAt))} on ${report.host}, in ${report.durationMillis} ms. ${report.system}.`),
          ),
        ),
        groups(report),
      );
    } catch (error) {
      if (error.name === 'AbortError') return;
      replace(body, h('div', { class: 'notice danger', role: 'alert' }, error.message));
    } finally {
      again.disabled = false;
    }
  }

  load();
  return () => controller?.abort();
}
