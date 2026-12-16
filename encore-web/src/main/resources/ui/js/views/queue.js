// SPDX-FileCopyrightText: 2026 Sveriges Television AB
//
// SPDX-License-Identifier: EUPL-1.2

import { api } from '../api.js';
import { h, replace } from '../dom.js';
import { formatTime } from '../format.js';

const REFRESH_MS = 5000;

// Queue items carry the server's local time without a zone, so it is shown as written, not converted.
function serverTime(value) {
  return value ? String(value).replace('T', ' ').replace(/\.\d+$/, '') : '—';
}

function queueLabel(name) {
  const number = /(\d+)$/.exec(name)?.[1];
  return number == null ? name : `Queue ${number}`;
}

export function renderQueue(view, ctx) {
  ctx.setTitle('Queue');
  let timer = null;
  let controller = null;
  let stopped = false;

  const stats = h('div', { class: 'stats' });
  const body = h('div', { class: 'table-wrap' }, h('div', { class: 'empty' }, 'Loading the queue…'));
  const updated = h('span', { class: 'hint' });

  replace(view,
    h('div', { class: 'page-head' },
      h('div', null,
        h('h1', { tabindex: '-1' }, 'Queue'),
        h('div', { class: 'page-sub' }, 'Jobs and segments waiting for a worker. Higher priority jobs go to lower-numbered queues.'),
      ),
    ),
    stats,
    h('section', { class: 'card', 'aria-label': 'Queued items' },
      h('div', { class: 'card-head' }, h('h2', null, 'Waiting'), h('div', { class: 'hint' }, updated)),
      h('div', { class: 'card-body flush' }, body),
    ),
  );

  async function load() {
    controller?.abort();
    controller = new AbortController();
    try {
      const [counts, items] = await Promise.all([api.queueCount(controller.signal), api.queue(controller.signal)]);
      const queues = Object.entries(counts ?? {}).filter(([name]) => name !== 'total');
      replace(stats,
        h('div', { class: 'card stat' }, h('div', { class: 'value' }, counts?.total ?? 0), h('div', { class: 'label' }, 'Waiting in total')),
        queues.map(([name, count]) => h('div', { class: 'card stat', title: name },
          h('div', { class: 'value' }, count), h('div', { class: 'label' }, queueLabel(name)))),
      );
      if (!items?.length) {
        replace(body, h('div', { class: 'empty' }, 'Nothing is waiting. New jobs start as soon as they are queued.'));
      } else {
        replace(body, h('table', { class: 'data' },
          h('thead', null, h('tr', null,
            h('th', { scope: 'col', class: 'num' }, '#'),
            h('th', { scope: 'col' }, 'Job'),
            h('th', { scope: 'col' }, 'Segment'),
            h('th', { scope: 'col', class: 'num' }, 'Priority'),
            h('th', { scope: 'col' }, 'Queued at (server time)'),
          )),
          h('tbody', null, items.map((item, index) => h('tr', null,
            h('td', { class: 'num' }, index + 1),
            h('td', null, h('a', { class: 'mono', href: `#/jobs/${item.id}` }, item.id)),
            h('td', null, item.segment ?? '—'),
            h('td', { class: 'num' }, item.priority),
            h('td', { class: 'nowrap mono' }, serverTime(item.created)),
          ))),
        ));
      }
      updated.textContent = `Updated ${formatTime(new Date())}`;
    } catch (error) {
      if (error.name === 'AbortError') return;
      replace(body, h('div', { class: 'empty' }, h('div', { class: 'notice danger', role: 'alert' }, error.message)));
    } finally {
      clearTimeout(timer);
      if (!stopped && document.visibilityState === 'visible') timer = setTimeout(load, REFRESH_MS);
    }
  }

  function onVisibility() {
    if (document.visibilityState === 'visible') load();
  }
  document.addEventListener('visibilitychange', onVisibility);
  load();

  return () => {
    stopped = true;
    controller?.abort();
    clearTimeout(timer);
    document.removeEventListener('visibilitychange', onVisibility);
  };
}
