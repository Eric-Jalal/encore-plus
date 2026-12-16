// SPDX-FileCopyrightText: 2026 Sveriges Television AB
//
// SPDX-License-Identifier: EUPL-1.2

import { api, jobsOf } from '../api.js';
import { field, h, option, replace } from '../dom.js';

// Fields Encore sets itself; a copied job leaves them out.
const READ_ONLY = ['id', 'createdDate', 'status', 'message', 'progress', 'speed', 'startedDate', 'completedDate',
  'output', 'qualityMetrics', '_links'];

const INPUT_TYPES = { AudioVideo: 'Audio and video', Video: 'Video', Audio: 'Audio' };

const NUMBER_FIELDS = {
  segmentLength: { label: 'Segment length (s)', positive: true },
  seekTo: { label: 'Seek to (s)' },
  duration: { label: 'Duration limit (s)' },
  thumbnailTime: { label: 'Thumbnail time (s)', positive: true },
};

const MAP_FIELDS = {
  profileParams: { label: 'Profile params (JSON object)', strings: false },
  logContext: { label: 'Log context (JSON object of strings)', strings: true },
};

const HINT_WAIT_MS = 600;
let descriptionsPromise = null;
// A draft whose create was refused because the session had ended; the form gets it back after sign-in.
let draftAfterSignIn = null;

// Field help from the api's own OpenAPI document, fetched once per page load.
function loadDescriptions() {
  descriptionsPromise ??= api.apiDocs().then((docs) => {
    const properties = docs?.components?.schemas?.EncoreJob?.properties ?? {};
    return Object.fromEntries(Object.entries(properties)
      .filter(([, schema]) => schema?.description)
      .map(([key, schema]) => [key, schema.description]));
  }).catch(() => {
    descriptionsPromise = null;
    return {};
  });
  return descriptionsPromise;
}

function emptyDraft() {
  return { profile: '', baseName: '', outputFolder: '', priority: 0, inputs: [{ type: 'AudioVideo', uri: '' }] };
}

function requestOf(job) {
  const draft = structuredClone(job);
  for (const key of READ_ONLY) delete draft[key];
  draft.inputs = (draft.inputs ?? []).map(({ analyzed: _analyzed, ...input }) => input);
  return draft;
}

function isBlank(value) {
  return value == null || String(value).trim() === '';
}

// The checks the api makes, done first so mistakes show next to the field.
function validate(draft) {
  const errors = {};
  for (const key of ['profile', 'baseName', 'outputFolder']) {
    if (isBlank(draft[key])) errors[key] = 'Required.';
  }
  const priority = draft.priority ?? 0;
  if (!Number.isInteger(priority) || priority < 0 || priority > 100) errors.priority = 'A whole number from 0 to 100.';
  for (const [key, spec] of Object.entries(NUMBER_FIELDS)) {
    const value = draft[key];
    if (value == null) continue;
    if (typeof value !== 'number' || Number.isNaN(value)) errors[key] = 'A number.';
    else if (spec.positive && value <= 0) errors[key] = 'Greater than 0.';
    else if (value < 0) errors[key] = 'Not negative.';
  }
  if (!Array.isArray(draft.inputs) || draft.inputs.length === 0) errors.inputs = 'Add at least one input.';
  else if (draft.inputs.some((input) => isBlank(input?.uri))) errors.inputs = 'Every input needs a URI.';
  else if (draft.inputs.some((input) => !(input?.type in INPUT_TYPES))) errors.inputs = 'Every input needs a type.';
  return errors;
}

export function renderNewJob(view, ctx, query) {
  ctx.setTitle('New job');
  if (!ctx.canWrite) {
    replace(view, h('div', { class: 'card empty' },
      h('h1', { tabindex: '-1' }, 'Creating jobs needs the admin role'),
      h('p', null, 'Your account can follow jobs but not create them.'),
      h('a', { href: '#/jobs' }, 'Back to the job list')));
    return undefined;
  }

  const fromId = query.get('from');
  let draft = emptyDraft();
  const kept = fromId ? null : draftAfterSignIn;
  draftAfterSignIn = null;
  if (kept) draft = kept;
  let mode = 'form';
  let descriptions = {};
  let source = null;
  const fields = {};
  const mapText = {};

  const formArea = h('div');
  const jsonArea = h('div', { hidden: true });
  const formError = h('div', { class: 'notice danger', role: 'alert', hidden: true });
  const submit = h('button', { class: 'btn primary', type: 'submit' }, 'Create job');
  const profiles = h('datalist', { id: 'profile-suggestions' });

  const formTab = h('button', { class: 'chip', type: 'button', 'aria-pressed': 'true', onclick: () => switchMode('form') }, 'Form');
  const jsonTab = h('button', { class: 'chip', type: 'button', 'aria-pressed': 'false', onclick: () => switchMode('json') }, 'JSON');
  const jsonText = h('textarea', { rows: 22, spellcheck: 'false', 'aria-label': 'Job as JSON' });
  const jsonField = field({
    label: 'Request body',
    control: jsonText,
    hint: 'The exact body sent to POST /encoreJobs. Every field of the API is available here.',
    wide: true,
  });
  jsonArea.append(jsonField);

  const heading = h('h1', { tabindex: '-1' }, fromId ? 'Run a job again' : 'New job');
  const sub = h('div', { class: 'page-sub' }, 'Encore queues the job and starts it when a worker is free.');

  replace(view,
    h('div', { class: 'crumbs' }, h('a', { href: '#/jobs' }, 'Jobs'), ' / New job'),
    h('div', { class: 'page-head' },
      h('div', null, heading, sub),
      h('div', { class: 'actions chips', role: 'group', 'aria-label': 'Edit as' }, formTab, jsonTab),
    ),
    h('form', { class: 'card', novalidate: true, onsubmit: onSubmit },
      h('div', { class: 'card-body' },
        formError,
        formArea,
        jsonArea,
        h('div', { class: 'form-actions' },
          submit,
          h('a', { class: 'btn ghost', href: fromId ? `#/jobs/${fromId}` : '#/jobs' }, 'Cancel'),
        ),
      ),
    ),
    profiles,
  );

  function setValue(key, value) {
    if (value === undefined) delete draft[key];
    else draft[key] = value;
  }

  function textField(key, label, { required, wide, placeholder, list } = {}) {
    const control = h('input', {
      type: 'text', value: draft[key] ?? '', placeholder, list, autocomplete: 'off', spellcheck: 'false',
      oninput: () => setValue(key, control.value === '' ? (required ? '' : undefined) : control.value),
    });
    fields[key] = field({ label, control, required, wide, hint: descriptions[key] ?? '' });
    return fields[key];
  }

  function numberField(key, label, { min, max, step } = {}) {
    const control = h('input', {
      type: 'number', value: draft[key] ?? '', min, max, step: step ?? 'any', inputmode: 'decimal',
      oninput: () => setValue(key, control.value === '' ? undefined : Number(control.value)),
    });
    fields[key] = field({ label, control, hint: descriptions[key] ?? '' });
    return fields[key];
  }

  function mapField(key, { label, strings }) {
    const initial = draft[key] && Object.keys(draft[key]).length ? JSON.stringify(draft[key], null, 2) : '';
    mapText[key] = initial;
    const control = h('textarea', {
      rows: 3, spellcheck: 'false', placeholder: strings ? '{ "team": "news" }' : '{ "height": 1080 }',
      oninput: () => { mapText[key] = control.value; },
    }, initial);
    fields[key] = field({ label, control, wide: true, hint: descriptions[key] ?? '' });
    return fields[key];
  }

  function inputsEditor() {
    const list = h('div', { class: 'stack tight' });
    const draw = () => {
      replace(list, draft.inputs.map((input, index) => {
        const type = h('select', {
          'aria-label': `Input ${index + 1} type`,
          onchange: () => { input.type = type.value; },
        }, Object.entries(INPUT_TYPES).map(([value, label]) => option(value, label, input.type)));
        const uri = h('input', {
          type: 'text', value: input.uri ?? '', placeholder: '/path/to/source.mxf', spellcheck: 'false',
          'aria-label': `Input ${index + 1} URI`,
          oninput: () => { input.uri = uri.value; },
        });
        return h('div', { class: 'input-row' },
          type,
          uri,
          h('button', {
            class: 'btn ghost small', type: 'button', disabled: draft.inputs.length === 1,
            'aria-label': `Remove input ${index + 1}`,
            onclick: () => { draft.inputs.splice(index, 1); draw(); },
          }, 'Remove'),
        );
      }));
    };
    draw();
    const error = h('div', { class: 'error', role: 'alert', hidden: true });
    const wrap = h('div', { class: 'field wide' },
      h('div', { class: 'label' }, 'Inputs', h('span', { class: 'req', 'aria-hidden': 'true' }, '*')),
      list,
      h('div', null, h('button', {
        class: 'btn small', type: 'button',
        onclick: () => { draft.inputs.push({ type: 'AudioVideo', uri: '' }); draw(); list.querySelector('div:last-child input')?.focus(); },
      }, 'Add input')),
      h('div', { class: 'hint' }, 'Labels, stream indexes, filters and other input settings are in the JSON view.'),
      error,
    );
    wrap.setError = (message) => {
      error.hidden = !message;
      error.textContent = message ?? '';
      list.querySelectorAll('input').forEach((uri) => {
        uri.setAttribute('aria-invalid', message && !uri.value.trim() ? 'true' : 'false');
      });
    };
    wrap.setHint = () => {};
    fields.inputs = wrap;
    return wrap;
  }

  function buildForm() {
    if (!Array.isArray(draft.inputs) || draft.inputs.length === 0) draft.inputs = [{ type: 'AudioVideo', uri: '' }];
    const advancedOpen = ['progressCallbackUri', 'segmentLength', 'seekTo', 'duration', 'thumbnailTime', 'debugOverlay',
      'profileParams', 'logContext'].some((key) => draft[key] != null && draft[key] !== false &&
      !(typeof draft[key] === 'object' && !Object.keys(draft[key]).length));

    const debug = h('input', { type: 'checkbox', checked: Boolean(draft.debugOverlay), onchange: () => setValue('debugOverlay', debug.checked || undefined) });
    replace(formArea,
      h('div', { class: 'form-grid' },
        textField('profile', 'Profile', { required: true, list: 'profile-suggestions', placeholder: 'program' }),
        textField('baseName', 'Base name', { required: true, placeholder: 'news_2026_12_16' }),
        textField('outputFolder', 'Output folder', { required: true, wide: true, placeholder: '/media/output/news' }),
        inputsEditor(),
        textField('externalId', 'External id', { placeholder: 'Your own reference' }),
        numberField('priority', 'Priority (0–100)', { min: 0, max: 100, step: 1 }),
      ),
      h('details', { class: 'more gap-top', open: advancedOpen },
        h('summary', null, 'More settings'),
        h('div', { class: 'form-grid' },
          textField('progressCallbackUri', 'Progress callback URI', { wide: true, placeholder: 'https://example.com/encore-callback' }),
          Object.entries(NUMBER_FIELDS).map(([key, spec]) => numberField(key, spec.label, { min: 0 })),
          h('div', { class: 'field' }, h('div', { class: 'label' }, 'Debug overlay'),
            h('label', { class: 'check' }, debug, 'Draw encoding details on the video')),
          Object.entries(MAP_FIELDS).map(([key, spec]) => mapField(key, spec)),
        ),
      ),
    );
  }

  function readMaps() {
    const errors = {};
    for (const [key, spec] of Object.entries(MAP_FIELDS)) {
      const text = (mapText[key] ?? '').trim();
      if (!text) {
        delete draft[key];
        continue;
      }
      try {
        const value = JSON.parse(text);
        if (value === null || typeof value !== 'object' || Array.isArray(value)) throw new Error('not an object');
        if (spec.strings && Object.values(value).some((v) => typeof v !== 'string')) {
          errors[key] = 'Every value must be a string.';
          continue;
        }
        draft[key] = value;
      } catch {
        errors[key] = 'Not a JSON object.';
      }
    }
    return errors;
  }

  function showErrors(errors) {
    for (const [key, wrap] of Object.entries(fields)) wrap.setError(errors[key]);
    const keys = Object.keys(errors);
    if (!keys.length) return true;
    if (mode === 'json' || keys.some((key) => !fields[key])) {
      formError.replaceChildren(h('div', null, h('strong', null, 'Check the request'),
        h('ul', { class: 'error-list' }, keys.map((key) => h('li', null, `${key}: ${errors[key]}`)))));
      formError.hidden = false;
    }
    const firstField = keys.map((key) => fields[key]).find(Boolean);
    if (mode === 'form' && firstField) {
      const details = firstField.closest('details');
      if (details) details.open = true;
      firstField.querySelector('input, select, textarea')?.focus();
    } else {
      formError.scrollIntoView({ block: 'nearest' });
    }
    return false;
  }

  function parseJson() {
    try {
      const value = JSON.parse(jsonText.value);
      if (value === null || typeof value !== 'object' || Array.isArray(value)) throw new Error('The request must be a JSON object.');
      jsonField.setError(null);
      return value;
    } catch (error) {
      jsonField.setError(error.message.startsWith('The request') ? error.message : `Not valid JSON: ${error.message}`);
      jsonText.focus();
      return null;
    }
  }

  function switchMode(next) {
    if (next === mode) return;
    formError.hidden = true;
    if (next === 'json') {
      const mapErrors = readMaps();
      if (!showErrors(mapErrors)) return;
      jsonText.value = JSON.stringify(draft, null, 2);
    } else {
      const parsed = parseJson();
      if (!parsed) return;
      draft = parsed;
      buildForm();
      applyDescriptions();
    }
    mode = next;
    formArea.hidden = mode !== 'form';
    jsonArea.hidden = mode !== 'json';
    formTab.setAttribute('aria-pressed', String(mode === 'form'));
    jsonTab.setAttribute('aria-pressed', String(mode === 'json'));
  }

  async function onSubmit(event) {
    event.preventDefault();
    formError.hidden = true;
    formError.className = 'notice danger';
    let body;
    if (mode === 'json') {
      body = parseJson();
      if (!body) return;
      if (!showErrors(validate(body))) return;
    } else {
      const errors = { ...readMaps(), ...validate(draft) };
      if (!showErrors(errors)) return;
      body = draft;
    }
    submit.disabled = true;
    submit.textContent = 'Creating…';
    try {
      const created = await api.createJob(body);
      ctx.notify(`Job ${created.baseName} created`);
      ctx.navigate(`#/jobs/${created.id}`);
    } catch (error) {
      if (error.status === 401 || error.status === 403) draftAfterSignIn = structuredClone(body);
      formError.replaceChildren(h('div', null, h('strong', null, 'Encore did not accept the job'), error.message));
      formError.hidden = false;
      formError.scrollIntoView({ block: 'nearest' });
      submit.disabled = false;
      submit.textContent = 'Create job';
    }
  }

  function applyDescriptions() {
    for (const [key, wrap] of Object.entries(fields)) {
      if (descriptions[key]) wrap.setHint(descriptions[key]);
    }
  }

  // Help text comes from the api's own OpenAPI document, so it stays in step with the api.
  // The form waits a moment for it, so the fields do not jump when it arrives.
  const hints = loadDescriptions().then((found) => {
    descriptions = found;
    applyDescriptions();
  });

  // Suggest the profiles recent jobs used; the api has no list of profiles.
  api.jobs({ page: 0, size: 100, sort: 'createdDate,desc' }).then((page) => {
    const names = [...new Set(jobsOf(page).map((job) => job.profile).filter(Boolean))].sort();
    replace(profiles, names.map((name) => h('option', { value: name })));
  }).catch(() => {});

  const firstDraw = Promise.race([hints, new Promise((resolve) => { setTimeout(resolve, HINT_WAIT_MS); })]);
  formArea.append(h('div', { class: 'empty' }, 'Loading the form…'));

  if (fromId) {
    Promise.all([api.job(fromId), firstDraw]).then(([job]) => {
      source = job;
      draft = requestOf(job);
      sub.textContent = `A copy of ${source.baseName}. Change what you need, then create the job.`;
      if (mode === 'json') jsonText.value = JSON.stringify(draft, null, 2);
      else {
        buildForm();
        applyDescriptions();
      }
    }).catch((error) => {
      buildForm();
      applyDescriptions();
      formError.replaceChildren(h('div', null, h('strong', null, 'The job to copy could not be loaded'), error.message));
      formError.hidden = false;
    });
  } else {
    firstDraw.then(() => {
      buildForm();
      applyDescriptions();
      if (kept) {
        formError.className = 'notice warn';
        formError.replaceChildren(h('div', null, h('strong', null, 'Your session had ended'),
          'The job was not created. Your entries are back: check them and create the job again.'));
        formError.hidden = false;
      }
    });
  }

  return undefined;
}
