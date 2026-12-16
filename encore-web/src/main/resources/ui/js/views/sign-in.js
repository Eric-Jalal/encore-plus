// SPDX-FileCopyrightText: 2026 Sveriges Television AB
//
// SPDX-License-Identifier: EUPL-1.2

import { api, setCsrf } from '../api.js';
import { field, h } from '../dom.js';

// The page to come back to after the provider's sign-in; the round trip through the provider loses the hash.
export const RETURN_TO_KEY = 'encore.returnTo';

function brand() {
  return h('div', { class: 'brand' }, h('img', { src: 'favicon.svg', alt: '' }), 'Encore');
}

function passwordForm(onSignedIn) {
  const username = h('input', { type: 'text', name: 'username', autocomplete: 'username', required: true });
  const password = h('input', { type: 'password', name: 'password', autocomplete: 'current-password', required: true });
  const error = h('div', { class: 'notice danger', role: 'alert', hidden: true });
  const submit = h('button', { class: 'btn primary block', type: 'submit' }, 'Sign in');

  const form = h('form', {
    novalidate: true,
    onsubmit: async (event) => {
      event.preventDefault();
      error.hidden = true;
      if (!username.value.trim() || !password.value) {
        error.textContent = 'Enter your username and password.';
        error.hidden = false;
        (username.value.trim() ? password : username).focus();
        return;
      }
      submit.disabled = true;
      submit.textContent = 'Signing in…';
      try {
        // A fresh token each time: the page may have sat open longer than the session lives.
        setCsrf((await api.session()).csrf);
        await api.signIn(username.value.trim(), password.value);
        await onSignedIn();
      } catch (e) {
        error.textContent = e.status === 401 ? 'Wrong username or password.' : e.message;
        error.hidden = false;
        password.value = '';
        password.focus();
        submit.disabled = false;
        submit.textContent = 'Sign in';
      }
    },
  },
  error,
  field({ label: 'Username', control: username }),
  field({ label: 'Password', control: password }),
  submit,
  );
  queueMicrotask(() => { if (!document.activeElement || document.activeElement === document.body) username.focus(); });
  return form;
}

export function renderSignIn(session, { onSignedIn }) {
  const options = session.signIn ?? {};
  const providers = options.providers ?? [];
  const parts = [];

  const params = new URLSearchParams(location.search);
  if (params.has('sign-in-error')) {
    parts.push(h('div', { class: 'notice danger', role: 'alert' },
      h('div', null, h('strong', null, 'Sign-in did not complete'),
        'Try again. If it keeps failing, the encore-web log says why.')));
    // Drop the marker, so a reload does not show the message again.
    history.replaceState(null, '', location.pathname + location.hash);
  }

  if (providers.length) {
    parts.push(h('div', { class: 'providers' },
      providers.map((provider) => h('a', {
        class: 'btn block',
        href: `../oauth2/authorization/${encodeURIComponent(provider.id)}`,
        onclick: () => {
          if (location.hash.startsWith('#/')) sessionStorage.setItem(RETURN_TO_KEY, location.hash);
        },
      }, `Continue with ${provider.name}`)),
    ));
  }
  if (providers.length && options.password) parts.push(h('div', { class: 'or' }, 'or with a password'));
  if (options.password) parts.push(passwordForm(onSignedIn));
  if (!providers.length && !options.password) {
    parts.push(h('div', { class: 'notice warn' },
      h('div', null, h('strong', null, 'No way to sign in is set up'),
        'Ask the person who runs Encore to add a sign-in provider or users.')));
  }

  return h('div', { class: 'signin' },
    h('div', { class: 'card' },
      brand(),
      h('h1', null, 'Sign in'),
      h('p', { class: 'page-sub' }, 'Manage and follow transcoding jobs.'),
      parts,
    ),
  );
}

export function renderNoAccess(session, { onSignOut }) {
  return h('div', { class: 'signin' },
    h('div', { class: 'card' },
      brand(),
      h('h1', null, 'No access yet'),
      h('p', { class: 'page-sub' },
        'You are signed in as ', h('strong', null, session.username ?? 'an unknown user'),
        ', but this account has no role in Encore. Ask the person who runs Encore to give you access.'),
      h('button', { class: 'btn block', type: 'button', onclick: onSignOut }, 'Sign out'),
    ),
  );
}
