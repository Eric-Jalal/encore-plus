// SPDX-FileCopyrightText: 2026 Sveriges Television AB
//
// SPDX-License-Identifier: EUPL-1.2

import { api, jobsOf } from '../api.js';
import { h, option, replace } from '../dom.js';
import {
  formatDateTime, formatElapsed, formatRelative, formatTime, isFinished, jobElapsed, STATUS_LABELS, STATUSES,
} from '../format.js';
import { progressBar, statusBadge } from './parts.js';

const SEARCH_FIELDS = {
  externalId: 'External id',
  baseName: 'Base name',
  profile: 'Profile',
};

const SORTS = {
  'createdDate,desc': 'Newest first',
  'createdDate,asc': 'Oldest first',
  'priority,desc': 'Highest priority',
  'priority,asc': 'Lowest priority',
};

const PAGE_SIZES = [10, 20, 50, 100];
const REFRESH_MS = 5000;

function readState(query) {
  const size = Number(query.get('size'));
  const field = query.get('field');
  return {
    status: STATUSES.includes(query.get('status')) ? query.get('status') : '',
    field: field in SEARCH_FIELDS ? field : 'externalId',
    q: query.get('q') ?? '',
    sort: query.get('sort') in SORTS ? query.get('sort') : 'createdDate,desc',
    page: Math.max(0, Number(query.get('page')) || 0),
    size: PAGE_SIZES.includes(size) ? size : 20,
  };
}

function writeState(state) {
  const query = new URLSearchParams();
  if (state.status) query.set('status', state.status);
  if (state.q) {
    query.set('field', state.field);
    query.set('q', state.q);
  }
  if (state.sort !== 'createdDate,desc') query.set('sort', state.sort);
  if (state.page) query.set('page', state.page);
  if (state.size !== 20) query.set('size', state.size);
  const text = query.toString();
  // Keeps the address shareable without re-rendering the page.
  history.replaceState(null, '', `#/jobs${text ? `?${text}` : ''}`);
}

export function renderJobs(view, ctx, query) {
  ctx.setTitle('Jobs');
  const state = readState(query);
  let controller = null;
  let timer = null;
  let autoRefresh = true;
  let stopped = false;

  const statusChips = h('div', { class: 'chips', role: 'group', 'aria-label': 'Filter by status' },
    [['', 'All'], ...STATUSES.map((s) => [s, STATUS_LABELS[s]])].map(([value, label]) =>
      h('button', {
        class: 'chip', type: 'button', 'aria-pressed': String(state.status === value && !state.q), dataset: { status: value },
        onclick: () => {
          state.status = value;
          state.q = '';
          searchInput.value = '';
          state.page = 0;
          update();
        },
      }, label)),
  );

  const fieldSelect = h('select', { 'aria-label': 'Search in' },
    Object.entries(SEARCH_FIELDS).map(([value, label]) => option(value, label, state.field)));
  const searchInput = h('input', { type: 'search', placeholder: 'Exact value', value: state.q, 'aria-label': 'Search value' });
  const searchForm = h('form', {
    class: 'search grow', role: 'search',
    onsubmit: (event) => {
      event.preventDefault();
      state.field = fieldSelect.value;
      state.q = searchInput.value.trim();
      state.status = '';
      state.page = 0;
      update();
    },
  }, fieldSelect, searchInput, h('button', { class: 'btn', type: 'submit' }, 'Search'));
  searchInput.addEventListener('search', () => {
    if (!searchInput.value && state.q) searchForm.requestSubmit();
  });

  const sortSelect = h('select', {
    'aria-label': 'Sort',
    onchange: () => {
      state.sort = sortSelect.value;
      state.page = 0;
      update();
    },
  }, Object.entries(SORTS).map(([value, label]) => option(value, label, state.sort)));
  sortSelect.style.width = 'auto';

  const filterNote = h('div', { class: 'hint', 'aria-live': 'polite' });
  const body = h('div', { class: 'table-wrap' }, h('div', { class: 'empty' }, 'Loading jobs…'));
  const pager = h('div', { class: 'pager' });
  const updated = h('span', { class: 'hint' });
  const refreshToggle = h('input', {
    type: 'checkbox', checked: true,
    onchange: () => {
      autoRefresh = refreshToggle.checked;
      schedule();
    },
  });

  replace(view,
    h('div', { class: 'page-head' },
      h('div', null,
        h('h1', { tabindex: '-1' }, 'Jobs'),
        h('div', { class: 'page-sub' }, 'Every transcoding job Encore knows about, newest first.'),
      ),
      h('div', { class: 'actions' },
        ctx.canWrite ? h('a', { class: 'btn primary', href: '#/new' }, 'New job') : null,
      ),
    ),
    h('section', { class: 'card', 'aria-label': 'Job list' },
      h('div', { class: 'toolbar' }, statusChips),
      h('div', { class: 'toolbar follows' },
        searchForm,
        h('div', { class: 'end' }, sortSelect),
      ),
      h('div', { class: 'toolbar follows last' },
        filterNote,
        h('div', { class: 'end' },
          updated,
          h('label', { class: 'check' }, refreshToggle, 'Live'),
        ),
      ),
      body,
      pager,
    ),
  );

  function update() {
    writeState(state);
    for (const chip of statusChips.children) {
      chip.setAttribute('aria-pressed', String(chip.dataset.status === state.status && !state.q));
    }
    filterNote.textContent = state.q
      ? `Showing jobs whose ${SEARCH_FIELDS[state.field].toLowerCase()} is exactly “${state.q}”. Status filters are off while searching.`
      : '';
    load();
  }

  async function load() {
    controller?.abort();
    controller = new AbortController();
    const filter = state.q ? { field: state.field, value: state.q } : { field: state.status ? 'status' : null, value: state.status };
    try {
      const page = await api.jobs({ ...filter, page: state.page, size: state.size, sort: state.sort }, controller.signal);
      // The page may have gone past the end, for example after jobs were removed.
      if (page.page && state.page > 0 && state.page >= page.page.totalPages) {
        state.page = Math.max(0, page.page.totalPages - 1);
        update();
        return;
      }
      renderRows(jobsOf(page), page.page);
      updated.textContent = `Updated ${formatTime(new Date())}`;
    } catch (error) {
      if (error.name === 'AbortError') return;
      replace(body, h('div', { class: 'empty' }, h('div', { class: 'notice danger', role: 'alert' }, error.message)));
      replace(pager);
    } finally {
      schedule();
    }
  }

  function schedule() {
    clearTimeout(timer);
    timer = null;
    if (!stopped && autoRefresh && document.visibilityState === 'visible') timer = setTimeout(load, REFRESH_MS);
  }

  function onVisibility() {
    if (document.visibilityState === 'visible' && autoRefresh) load();
    else schedule();
  }
  document.addEventListener('visibilitychange', onVisibility);

  function renderRows(jobs, page) {
    // The table is redrawn on every refresh; keyboard focus goes back to the same job.
    const focusKey = body.contains(document.activeElement) ? document.activeElement.dataset?.key : null;
    if (!jobs.length) {
      const filtered = state.q || state.status;
      replace(body, h('div', { class: 'empty' },
        filtered ? 'No jobs match this filter.' : 'No jobs yet.',
        !filtered && ctx.canWrite ? h('div', null, h('a', { href: '#/new' }, 'Create the first job')) : null,
      ));
    } else {
      const now = Date.now();
      replace(body, h('table', { class: 'data' },
        h('thead', null, h('tr', null,
          h('th', { scope: 'col' }, 'Status'),
          h('th', { scope: 'col', class: 'col-job' }, 'Job'),
          h('th', { scope: 'col', class: 'hide-sm' }, 'Profile'),
          h('th', { scope: 'col', class: 'num hide-md' }, 'Priority'),
          h('th', { scope: 'col' }, 'Progress'),
          h('th', { scope: 'col', class: 'hide-sm' }, 'Created'),
          h('th', { scope: 'col', class: 'num hide-md' }, 'Run time'),
        )),
        h('tbody', null, jobs.map((job) => jobRow(job, now))),
      ));
      if (focusKey) body.querySelector(`[data-key="${focusKey}"]`)?.focus({ preventScroll: true });
    }
    renderPager(page, jobs.length);
  }

  function jobRow(job, now) {
    const href = `#/jobs/${job.id}`;
    return h('tr', {
      class: 'link',
      onclick: (event) => {
        if (event.target.closest('a') || getSelection().toString()) return;
        ctx.navigate(href);
      },
    },
    h('td', null, statusBadge(job.status)),
    h('td', { class: 'col-job' },
      h('a', { class: 'cell-main', href, dataset: { key: `job-${job.id}` } }, job.baseName),
      job.externalId ? h('div', { class: 'cell-sub mono' }, job.externalId) : null,
    ),
    h('td', { class: 'hide-sm' }, job.profile),
    h('td', { class: 'num hide-md' }, job.priority),
    // A failed or cancelled job shows how far it got, if it got anywhere.
    h('td', null, isFinished(job.status) && job.status !== 'SUCCESSFUL' && !job.progress
      ? h('span', { class: 'hint' }, '—')
      : progressBar(job)),
    h('td', { class: 'nowrap hide-sm', title: formatDateTime(job.createdDate) }, formatRelative(job.createdDate, now)),
    h('td', { class: 'num nowrap hide-md' }, formatElapsed(jobElapsed(job, now))),
    );
  }

  function renderPager(page, count) {
    if (!page) {
      replace(pager);
      return;
    }
    const first = page.totalElements ? page.number * page.size + 1 : 0;
    const last = page.number * page.size + count;
    const sizeSelect = h('select', {
      'aria-label': 'Jobs per page',
      onchange: () => {
        state.size = Number(sizeSelect.value);
        state.page = 0;
        update();
      },
    }, PAGE_SIZES.map((size) => option(String(size), `${size} per page`, String(state.size))));
    replace(pager,
      h('span', null, page.totalElements ? `${first}–${last} of ${page.totalElements}` : '0 jobs'),
      h('div', { class: 'end' },
        sizeSelect,
        h('button', {
          class: 'btn small', type: 'button', disabled: page.number <= 0,
          onclick: () => { state.page -= 1; update(); },
        }, 'Previous'),
        h('button', {
          class: 'btn small', type: 'button', disabled: page.number + 1 >= page.totalPages,
          onclick: () => { state.page += 1; update(); },
        }, 'Next'),
      ),
    );
  }

  update();

  return () => {
    stopped = true;
    controller?.abort();
    clearTimeout(timer);
    document.removeEventListener('visibilitychange', onVisibility);
  };
}
