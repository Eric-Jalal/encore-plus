// SPDX-FileCopyrightText: 2026 Sveriges Television AB
//
// SPDX-License-Identifier: EUPL-1.2

import { api } from '../api.js';
import { confirmDialog, copyText, h, replace } from '../dom.js';
import {
  describeMedia, fileName, formatBitrate, formatBytes, formatDateTime, formatElapsed, formatMediaDuration,
  formatNumber, isCancellable, isFinished, jobElapsed,
} from '../format.js';
import { progressBar, statusBadge } from './parts.js';

const REFRESH_MS = 2000;

function facts(rows) {
  return h('dl', { class: 'facts' }, rows.filter(Boolean).flatMap(([label, value]) => [
    h('dt', null, label),
    h('dd', null, value == null || value === '' ? '—' : value),
  ]));
}

function card(title, content, extra) {
  return h('section', { class: 'card' },
    h('div', { class: 'card-head' }, h('h2', null, title), extra),
    content,
  );
}

function copyButton(text, label, ctx) {
  return h('button', {
    class: 'btn ghost small', type: 'button', title: `Copy ${label}`, dataset: { key: `copy-${label}` },
    onclick: async () => ctx.notify(await copyText(text) ? `Copied ${label}` : 'Copying is blocked in this browser', 'info'),
  }, 'Copy');
}

function keyValues(map) {
  const entries = Object.entries(map ?? {});
  if (!entries.length) return null;
  return h('span', { class: 'mono' }, entries.map(([k, v]) => `${k}=${v ?? ''}`).join(', '));
}

function inputsTable(inputs) {
  return h('div', { class: 'table-wrap' }, h('table', { class: 'data' },
    h('thead', null, h('tr', null,
      h('th', { scope: 'col' }, 'Type'),
      h('th', { scope: 'col' }, 'URI'),
      h('th', { scope: 'col', class: 'hide-sm' }, 'Labels'),
      h('th', { scope: 'col', class: 'hide-sm' }, 'Analyzed'),
    )),
    h('tbody', null, inputs.map((input) => h('tr', null,
      h('td', { class: 'nowrap' }, input.type),
      h('td', null,
        h('div', { class: 'mono break' }, input.uri),
        keyValues(input.params) ? h('div', { class: 'cell-sub' }, 'Params: ', keyValues(input.params)) : null,
        input.seekTo != null ? h('div', { class: 'cell-sub' }, `Seek to ${input.seekTo} s`) : null,
      ),
      h('td', { class: 'hide-sm' }, [input.videoLabel && `video: ${input.videoLabel}`, input.audioLabel && `audio: ${input.audioLabel}`]
        .filter(Boolean).join(', ') || '—'),
      h('td', { class: 'hide-sm' }, input.analyzed
        ? [describeMedia(input.analyzed), input.analyzed.duration != null ? ` · ${formatMediaDuration(input.analyzed.duration)}` : '']
        : h('span', { class: 'hint' }, 'Not yet')),
    ))),
  ));
}

function outputsTable(outputs) {
  return h('div', { class: 'table-wrap' }, h('table', { class: 'data' },
    h('thead', null, h('tr', null,
      h('th', { scope: 'col' }, 'File'),
      h('th', { scope: 'col' }, 'Streams'),
      h('th', { scope: 'col', class: 'num' }, 'Duration'),
      h('th', { scope: 'col', class: 'num hide-sm' }, 'Bitrate'),
      h('th', { scope: 'col', class: 'num' }, 'Size'),
    )),
    h('tbody', null, outputs.map((file) => h('tr', null,
      h('td', null,
        h('div', { class: 'cell-main' }, fileName(file.file)),
        h('div', { class: 'cell-sub mono' }, file.file),
      ),
      h('td', null, describeMedia(file) || file.format || '—'),
      h('td', { class: 'num nowrap' }, file.duration != null ? formatMediaDuration(file.duration) : '—'),
      h('td', { class: 'num nowrap hide-sm' }, formatBitrate(file.overallBitrate) ?? '—'),
      h('td', { class: 'num nowrap' }, formatBytes(file.fileSize)),
    ))),
  ));
}

function metricsTable(metrics) {
  const rows = Object.entries(metrics).flatMap(([output, byMetric]) =>
    Object.entries(byMetric ?? {}).map(([metric, pooled]) => h('tr', null,
      h('td', { class: 'mono break' }, output),
      h('td', null, metric),
      h('td', { class: 'num' }, formatNumber(pooled?.mean)),
      h('td', { class: 'num hide-sm' }, formatNumber(pooled?.harmonic_mean)),
      h('td', { class: 'num' }, `${formatNumber(pooled?.min)} – ${formatNumber(pooled?.max)}`),
    )));
  return h('div', { class: 'table-wrap' }, h('table', { class: 'data' },
    h('thead', null, h('tr', null,
      h('th', { scope: 'col' }, 'Output'),
      h('th', { scope: 'col' }, 'Metric'),
      h('th', { scope: 'col', class: 'num' }, 'Mean'),
      h('th', { scope: 'col', class: 'num hide-sm' }, 'Harmonic mean'),
      h('th', { scope: 'col', class: 'num' }, 'Min – max'),
    )),
    h('tbody', null, rows),
  ));
}

export function renderJob(view, ctx, id) {
  ctx.setTitle('Job');
  let timer = null;
  let controller = null;
  let stopped = false;
  let jsonOpen = false;
  let first = true;

  replace(view, h('div', { class: 'empty' }, h('h1', { tabindex: '-1', class: 'visually-hidden' }, 'Job'), 'Loading job…'));

  async function load() {
    controller?.abort();
    controller = new AbortController();
    try {
      const job = await api.job(id, controller.signal);
      render(job);
      if (!isFinished(job.status)) schedule();
    } catch (error) {
      if (error.name === 'AbortError') return;
      if (error.status === 404) {
        replace(view, h('div', { class: 'card empty' },
          h('h1', { tabindex: '-1' }, 'Job not found'),
          h('p', null, `No job has the id ${id}. It may have been removed when its data expired.`),
          h('a', { href: '#/jobs' }, 'Back to the job list')));
        return;
      }
      if (first) {
        replace(view, h('div', { class: 'notice danger', role: 'alert' }, error.message));
      } else {
        ctx.notify(`Could not refresh the job: ${error.message}`, 'danger');
        schedule();
      }
    }
  }

  function schedule() {
    clearTimeout(timer);
    if (!stopped) timer = setTimeout(load, REFRESH_MS);
  }

  async function cancel(job) {
    const ok = await confirmDialog({
      title: 'Cancel this job?',
      body: job.status === 'IN_PROGRESS'
        ? 'Encore stops the running transcode. A partly written output file may be left in the output folder.'
        : 'The job leaves the queue and will not run.',
      confirmLabel: 'Cancel job',
      danger: true,
    });
    if (!ok) return;
    try {
      await api.cancelJob(job.id);
      ctx.notify('Cancel requested');
      load();
    } catch (error) {
      ctx.notify(error.message, 'danger');
    }
  }

  function render(job) {
    ctx.setTitle(job.baseName);
    const finished = isFinished(job.status);
    const scrollY = window.scrollY;
    // The page is redrawn on every refresh; keyboard focus goes back to the same control.
    const focusKey = view.contains(document.activeElement) ? document.activeElement.dataset?.key : null;
    const actions = [];
    if (ctx.canWrite) {
      actions.push(h('a', { class: 'btn', href: `#/new?from=${job.id}`, dataset: { key: 'run-again' } }, 'Run again'));
      if (isCancellable(job.status)) {
        actions.push(h('button', { class: 'btn danger', type: 'button', dataset: { key: 'cancel' }, onclick: () => cancel(job) }, 'Cancel job'));
      }
    }

    const json = h('details', {
      class: 'card', open: jsonOpen,
      ontoggle: () => { jsonOpen = json.open; },
    },
    h('summary', { dataset: { key: 'json' } }, 'Job as JSON'),
    h('pre', { class: 'json' }, JSON.stringify(stripLinks(job), null, 2)),
    );

    const messageNotice = job.message
      ? h('div', { class: job.status === 'FAILED' ? 'notice danger' : 'notice warn', role: job.status === 'FAILED' ? 'alert' : null },
        h('div', null, h('strong', null, job.status === 'FAILED' ? 'The job failed' : 'Message'), h('div', { class: 'mono' }, job.message)))
      : null;

    replace(view,
      h('div', { class: 'crumbs' }, h('a', { href: '#/jobs' }, 'Jobs'), ' / ', h('span', { class: 'mono' }, job.id)),
      h('div', { class: 'page-head' },
        h('div', null,
          h('div', { class: 'title-row' },
            h('h1', { tabindex: '-1', class: 'break' }, job.baseName),
            statusBadge(job.status),
          ),
          h('div', { class: 'page-sub' }, `Profile ${job.profile} · priority ${job.priority}`,
            job.externalId ? [' · external id ', h('span', { class: 'mono' }, job.externalId)] : null),
        ),
        h('div', { class: 'actions' }, actions),
      ),
      messageNotice,
      h('div', { class: 'grid-2' },
        card('Progress', h('div', { class: 'card-body' },
          progressBar(job, true),
          h('div', { class: 'gap-top' }, facts([
            ['Created', formatDateTime(job.createdDate)],
            ['Started', job.startedDate ? formatDateTime(job.startedDate) : 'Not yet'],
            ['Finished', job.completedDate ? formatDateTime(job.completedDate) : finished ? '—' : 'Not yet'],
            ['Run time', formatElapsed(jobElapsed(job))],
            job.speed != null ? ['Speed', `${formatNumber(job.speed)}× real time`] : null,
          ])),
        ), finished ? null : h('span', { class: 'hint' }, 'Updates live')),
        card('Request', h('div', { class: 'card-body' }, facts([
          ['Job id', h('span', { class: 'copy' }, h('span', { class: 'mono break' }, job.id), copyButton(job.id, 'job id', ctx))],
          ['Output folder', h('span', { class: 'mono break' }, job.outputFolder)],
          ['Base name', h('span', { class: 'mono break' }, job.baseName)],
          job.segmentLength != null ? ['Segment length', `${job.segmentLength} s`] : null,
          job.seekTo != null ? ['Seek to', `${job.seekTo} s`] : null,
          job.duration != null ? ['Duration limit', `${job.duration} s`] : null,
          job.thumbnailTime != null ? ['Thumbnail time', `${job.thumbnailTime} s`] : null,
          job.debugOverlay ? ['Debug overlay', 'On'] : null,
          ['Callback', job.progressCallbackUri ? h('span', { class: 'mono break' }, job.progressCallbackUri) : 'None'],
          Object.keys(job.profileParams ?? {}).length ? ['Profile params', keyValues(job.profileParams)] : null,
          Object.keys(job.logContext ?? {}).length ? ['Log context', keyValues(job.logContext)] : null,
        ]))),
      ),
      card(`Inputs (${job.inputs?.length ?? 0})`, h('div', { class: 'card-body flush' }, inputsTable(job.inputs ?? []))),
      job.output?.length
        ? card(`Outputs (${job.output.length})`, h('div', { class: 'card-body flush' }, outputsTable(job.output)))
        : null,
      Object.keys(job.qualityMetrics ?? {}).length
        ? card('Quality metrics', h('div', { class: 'card-body flush' }, metricsTable(job.qualityMetrics)))
        : null,
      json,
    );

    if (first) {
      view.querySelector('h1')?.focus({ preventScroll: true });
      first = false;
    } else {
      window.scrollTo(0, scrollY);
      if (focusKey) view.querySelector(`[data-key="${focusKey}"]`)?.focus({ preventScroll: true });
    }
  }

  load();

  return () => {
    stopped = true;
    controller?.abort();
    clearTimeout(timer);
  };
}

function stripLinks(job) {
  const { _links: _ignored, ...rest } = job;
  return rest;
}
