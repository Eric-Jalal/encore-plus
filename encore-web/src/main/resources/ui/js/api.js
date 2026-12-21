// SPDX-FileCopyrightText: 2026 Sveriges Television AB
//
// SPDX-License-Identifier: EUPL-1.2

// The ui talks only to encore's own api, through paths relative to the ui, so it keeps working
// behind a proxy that serves encore under a path prefix.

const root = new URL('../', document.baseURI);
const SAFE_METHODS = new Set(['GET', 'HEAD', 'OPTIONS']);

let csrf = null;

export function setCsrf(value) {
  csrf = value ?? null;
}

export class ApiError extends Error {
  constructor(status, message, problem) {
    super(message);
    this.status = status;
    this.problem = problem ?? null;
  }
}

export function apiUrl(path) {
  return new URL(path, root);
}

async function request(path, { method = 'GET', json, form, signal, quiet } = {}) {
  const headers = {
    Accept: 'application/hal+json, application/json;q=0.9, application/problem+json;q=0.8',
    // Asks the server for a plain 401 instead of the browser's own password dialog.
    'X-Requested-With': 'XMLHttpRequest',
  };
  let body;
  if (json !== undefined) {
    headers['Content-Type'] = 'application/json';
    body = JSON.stringify(json);
  } else if (form) {
    body = new URLSearchParams(form);
  }
  if (!SAFE_METHODS.has(method) && csrf) headers[csrf.headerName] = csrf.token;

  let response;
  try {
    response = await fetch(apiUrl(path), { method, headers, body, credentials: 'same-origin', cache: 'no-store', signal });
  } catch (error) {
    if (error.name === 'AbortError') throw error;
    throw new ApiError(0, 'Encore could not be reached. Check the connection and try again.');
  }

  if (!response.ok) {
    const error = await toError(response);
    if (!quiet && (response.status === 401 || response.status === 403)) {
      window.dispatchEvent(new CustomEvent('encore:auth-changed', { detail: error }));
    }
    throw error;
  }
  if (response.status === 204) return null;
  const text = await response.text();
  return text ? JSON.parse(text) : null;
}

async function toError(response) {
  let problem = null;
  try {
    problem = await response.json();
  } catch {
    // Not every error has a body.
  }
  return new ApiError(response.status, problem?.detail || problem?.message || describeStatus(response.status), problem);
}

function describeStatus(status) {
  if (status === 401) return 'Your session has ended. Sign in again.';
  if (status === 403) return 'Your account is not allowed to do this.';
  if (status === 404) return 'Not found.';
  if (status === 409) return 'The job changed in the meantime. Reload and try again.';
  if (status >= 500) return `Encore had a problem (HTTP ${status}). Try again; if it keeps happening, check the encore-web log.`;
  return `The request failed (HTTP ${status}).`;
}

function query(params) {
  const search = new URLSearchParams();
  for (const [key, value] of Object.entries(params)) {
    if (value !== undefined && value !== null && value !== '') search.set(key, value);
  }
  const text = search.toString();
  return text ? `?${text}` : '';
}

const SEARCHES = {
  status: 'findByStatus',
  externalId: 'findByExternalId',
  baseName: 'findByBaseName',
  profile: 'findByProfile',
};

export const api = {
  session: () => request('ui/session', { quiet: true }),
  signIn: (username, password) => request('ui/sign-in', { method: 'POST', form: { username, password }, quiet: true }),
  signOut: () => request('ui/sign-out', { method: 'POST', quiet: true }),

  // One filter at a time: the api searches by a single field.
  jobs({ field, value, page, size, sort }, signal) {
    const paging = { page, size, sort };
    if (field && value) return request(`encoreJobs/search/${SEARCHES[field]}${query({ [field]: value, ...paging })}`, { signal });
    return request(`encoreJobs${query(paging)}`, { signal });
  },
  job: (id, signal) => request(`encoreJobs/${encodeURIComponent(id)}`, { signal }),
  createJob: (job) => request('encoreJobs', { method: 'POST', json: job }),
  cancelJob: (id) => request(`encoreJobs/${encodeURIComponent(id)}/cancel`, { method: 'POST' }),
  queue: (signal) => request('queue', { signal }),
  queueCount: (signal) => request('queueCount', { signal }),
  apiDocs: () => request('v3/api-docs', { quiet: true }),
  doctor: (signal) => request('doctor', { signal }),
};

export const jobsOf = (page) => page?._embedded?.encoreJobs ?? [];
