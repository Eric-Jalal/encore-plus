// SPDX-FileCopyrightText: 2026 Sveriges Television AB
//
// SPDX-License-Identifier: EUPL-1.2

import { api, ApiError, apiUrl, setCsrf } from './api.js';
import { h, replace } from './dom.js';
import { renderHealth } from './views/health.js';
import { renderJob } from './views/job.js';
import { renderJobs } from './views/jobs.js';
import { renderNewJob } from './views/new-job.js';
import { renderQueue } from './views/queue.js';
import { renderNoAccess, renderSignIn, RETURN_TO_KEY } from './views/sign-in.js';

const app = document.getElementById('app');
const toasts = document.getElementById('toasts');

const state = {
  session: null,
  view: null,
  cleanup: null,
  nav: null,
};

const ROUTES = [
  { pattern: /^\/jobs\/?$/, nav: 'jobs', render: (view, ctx, _match, query) => renderJobs(view, ctx, query) },
  { pattern: /^\/jobs\/([0-9a-fA-F-]{36})$/, nav: 'jobs', render: (view, ctx, match) => renderJob(view, ctx, match[1]) },
  { pattern: /^\/new$/, nav: 'new', render: (view, ctx, _match, query) => renderNewJob(view, ctx, query) },
  { pattern: /^\/queue$/, nav: 'queue', render: (view, ctx) => renderQueue(view, ctx) },
  { pattern: /^\/health$/, nav: 'health', render: (view, ctx) => renderHealth(view, ctx) },
];

function canWrite() {
  return state.session?.roles?.includes('ADMIN') ?? false;
}

function notify(message, kind = 'info') {
  const toast = h('div', { class: kind === 'danger' ? 'toast danger' : 'toast' }, message);
  toasts.append(toast);
  setTimeout(() => toast.remove(), kind === 'danger' ? 8000 : 4000);
}

function navigate(hash) {
  if (location.hash === hash) route();
  else location.hash = hash;
}

function context() {
  return {
    session: state.session,
    canWrite: canWrite(),
    notify,
    navigate,
    setTitle: (title) => { document.title = title ? `${title} · Encore` : 'Encore'; },
  };
}

function parseHash() {
  const raw = location.hash.replace(/^#/, '') || '/jobs';
  const [path, search = ''] = raw.split('?');
  return { path, query: new URLSearchParams(search) };
}

function route() {
  if (!state.view) return;
  state.cleanup?.();
  state.cleanup = null;

  const { path, query } = parseHash();
  if (path === '/' || path === '') {
    location.replace('#/jobs');
    return;
  }
  const found = ROUTES.find((r) => r.pattern.test(path));
  for (const link of state.nav.querySelectorAll('a[data-nav]')) {
    if (found && link.dataset.nav === found.nav) link.setAttribute('aria-current', 'page');
    else link.removeAttribute('aria-current');
  }
  if (!found) {
    replace(state.view, notFound());
    return;
  }
  const cleanup = found.render(state.view, context(), path.match(found.pattern), query);
  state.cleanup = typeof cleanup === 'function' ? cleanup : null;
  // Move focus to the new page's heading, so keyboard and screen reader users start there.
  state.view.querySelector('h1')?.focus({ preventScroll: true });
  window.scrollTo(0, 0);
}

function notFound() {
  return h('div', { class: 'card empty' },
    h('h1', { tabindex: '-1' }, 'Page not found'),
    h('p', null, h('a', { href: '#/jobs' }, 'Go to the job list')),
  );
}

function roleLabel(session) {
  if (session.roles.includes('ADMIN')) return 'Admin';
  if (session.roles.includes('USER')) return 'Viewer';
  return 'No access';
}

function shell() {
  const session = state.session;
  const links = [
    h('a', { href: '#/jobs', 'data-nav': 'jobs' }, 'Jobs'),
    h('a', { href: '#/queue', 'data-nav': 'queue' }, 'Queue'),
    canWrite() ? h('a', { href: '#/new', 'data-nav': 'new' }, 'New job') : null,
    canWrite() ? h('a', { href: '#/health', 'data-nav': 'health' }, 'Health') : null,
  ];
  state.nav = h('nav', { class: 'nav', 'aria-label': 'Main' }, links);

  const end = h('div', { class: 'topbar-end' },
    h('a', { href: apiUrl('swagger-ui/index.html').href, target: '_blank', rel: 'noopener', class: 'hide-sm' }, 'API docs'),
  );
  if (session.securityEnabled) {
    end.append(
      h('div', { class: 'user' },
        h('span', { class: 'user-name', title: session.username }, session.username),
        h('span', { class: 'badge role' }, roleLabel(session)),
      ),
      h('button', { class: 'btn ghost small', type: 'button', onclick: signOut }, 'Sign out'),
    );
  } else {
    end.append(h('span', { class: 'badge warn', title: 'encore-settings.security.enabled is false: anyone who can reach Encore can create and cancel jobs.' }, 'Open access'));
  }

  state.view = h('main', { class: 'page', id: 'main' });
  replace(app,
    h('header', { class: 'topbar' },
      h('a', { class: 'brand', href: '#/jobs' }, h('img', { src: 'favicon.svg', alt: '' }), 'Encore'),
      state.nav,
      end,
    ),
    state.view,
  );
}

async function signOut() {
  try {
    await api.signOut();
  } catch (error) {
    notify(error.message, 'danger');
  }
  await refreshSession();
}

async function refreshSession() {
  const before = state.session;
  state.session = await api.session();
  setCsrf(state.session.csrf);
  const same = before && before.signedIn === state.session.signedIn && before.username === state.session.username &&
    before.roles.join() === state.session.roles.join();
  if (!same || !state.view) show();
}

function show() {
  state.cleanup?.();
  state.cleanup = null;
  state.view = null;
  const session = state.session;
  if (session.securityEnabled && !session.signedIn) {
    document.title = 'Sign in · Encore';
    replace(app, renderSignIn(session, { onSignedIn: refreshSession }));
    return;
  }
  if (session.securityEnabled && session.roles.length === 0) {
    document.title = 'No access · Encore';
    replace(app, renderNoAccess(session, { onSignOut: signOut }));
    return;
  }
  const returnTo = sessionStorage.getItem(RETURN_TO_KEY);
  if (returnTo) {
    sessionStorage.removeItem(RETURN_TO_KEY);
    if (returnTo.startsWith('#/')) history.replaceState(null, '', returnTo);
  }
  shell();
  route();
}

async function start() {
  window.addEventListener('hashchange', route);
  // A 401 or 403 from the api may mean the session ended or the role changed: ask again.
  window.addEventListener('encore:auth-changed', () => {
    refreshSession().catch(() => {});
  });
  try {
    await refreshSession();
  } catch (error) {
    replace(app, h('div', { class: 'page' },
      h('div', { class: 'notice danger' },
        h('div', null,
          h('strong', null, 'Encore could not be loaded'),
          error instanceof ApiError ? error.message : String(error),
        ),
      ),
      h('button', { class: 'btn', type: 'button', onclick: () => location.reload() }, 'Try again'),
    ));
  }
}

start();
