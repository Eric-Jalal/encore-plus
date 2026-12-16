// SPDX-FileCopyrightText: 2026 Sveriges Television AB
//
// SPDX-License-Identifier: EUPL-1.2

export const STATUSES = ['NEW', 'QUEUED', 'IN_PROGRESS', 'SUCCESSFUL', 'FAILED', 'CANCELLED'];

export const STATUS_LABELS = {
  NEW: 'New',
  QUEUED: 'Queued',
  IN_PROGRESS: 'In progress',
  SUCCESSFUL: 'Successful',
  FAILED: 'Failed',
  CANCELLED: 'Cancelled',
};

const FINISHED = new Set(['SUCCESSFUL', 'FAILED', 'CANCELLED']);
const CANCELLABLE = new Set(['NEW', 'QUEUED', 'IN_PROGRESS']);

export const isFinished = (status) => FINISHED.has(status);
export const isCancellable = (status) => CANCELLABLE.has(status);

const dateTimeFormat = new Intl.DateTimeFormat(undefined, { dateStyle: 'medium', timeStyle: 'medium' });
const timeFormat = new Intl.DateTimeFormat(undefined, { timeStyle: 'medium' });
const relativeFormat = new Intl.RelativeTimeFormat(undefined, { numeric: 'auto' });
const numberFormat = new Intl.NumberFormat(undefined, { maximumFractionDigits: 2 });

export function formatDateTime(value) {
  if (!value) return '—';
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? String(value) : dateTimeFormat.format(date);
}

export function formatTime(date) {
  return timeFormat.format(date);
}

export function formatRelative(value, now = Date.now()) {
  if (!value) return '—';
  const time = new Date(value).getTime();
  if (Number.isNaN(time)) return String(value);
  const seconds = Math.round((time - now) / 1000);
  const abs = Math.abs(seconds);
  if (abs < 45) return relativeFormat.format(seconds, 'second');
  if (abs < 45 * 60) return relativeFormat.format(Math.round(seconds / 60), 'minute');
  if (abs < 22 * 3600) return relativeFormat.format(Math.round(seconds / 3600), 'hour');
  if (abs < 26 * 86400) return relativeFormat.format(Math.round(seconds / 86400), 'day');
  return formatDateTime(value);
}

// Wall-clock time between two moments, such as how long a job has run.
export function formatElapsed(ms) {
  if (ms == null || Number.isNaN(ms)) return '—';
  const total = Math.max(0, Math.round(ms / 1000));
  const hours = Math.floor(total / 3600);
  const minutes = Math.floor((total % 3600) / 60);
  const seconds = total % 60;
  if (hours) return `${hours} h ${minutes} min`;
  if (minutes) return `${minutes} min ${seconds} s`;
  return `${seconds} s`;
}

export function jobElapsed(job, now = Date.now()) {
  if (!job.startedDate) return null;
  const start = new Date(job.startedDate).getTime();
  const end = job.completedDate ? new Date(job.completedDate).getTime() : now;
  return end - start;
}

// Media duration in seconds, as h:mm:ss.s.
export function formatMediaDuration(seconds) {
  if (seconds == null || Number.isNaN(Number(seconds))) return '—';
  const value = Number(seconds);
  const hours = Math.floor(value / 3600);
  const minutes = Math.floor((value % 3600) / 60);
  const rest = (value % 60).toFixed(1).padStart(4, '0');
  return hours ? `${hours}:${String(minutes).padStart(2, '0')}:${rest}` : `${minutes}:${rest}`;
}

export function formatBytes(bytes) {
  if (bytes == null) return '—';
  const units = ['B', 'KB', 'MB', 'GB', 'TB'];
  let value = Number(bytes);
  let unit = 0;
  while (value >= 1000 && unit < units.length - 1) {
    value /= 1000;
    unit += 1;
  }
  return `${numberFormat.format(value)} ${units[unit]}`;
}

export function formatBitrate(bitsPerSecond) {
  if (!bitsPerSecond) return null;
  const value = Number(bitsPerSecond);
  return value >= 1e6 ? `${numberFormat.format(value / 1e6)} Mb/s` : `${numberFormat.format(value / 1e3)} kb/s`;
}

export function formatNumber(value) {
  return value == null ? '—' : numberFormat.format(value);
}

// One line describing a media file the way media-analyzer reports it; identical streams are counted, not repeated.
export function describeMedia(file) {
  if (!file) return '';
  const parts = [];
  for (const video of file.videoStreams ?? []) {
    const size = video.width && video.height ? `${video.width}×${video.height}` : null;
    const fps = video.frameRate ? `${formatFraction(video.frameRate)} fps` : null;
    parts.push([video.codec ?? video.format, size, fps].filter(Boolean).join(' '));
  }
  for (const audio of file.audioStreams ?? []) {
    const channels = audio.channels ? `${audio.channels} ch` : null;
    const rate = audio.samplingRate ? `${numberFormat.format(audio.samplingRate / 1000)} kHz` : null;
    parts.push([audio.codec ?? audio.format, channels, rate].filter(Boolean).join(' '));
  }
  if (!parts.length && file.width && file.height) parts.push(`${file.format ?? 'image'} ${file.width}×${file.height}`);
  const counts = new Map();
  for (const part of parts) counts.set(part, (counts.get(part) ?? 0) + 1);
  return [...counts].map(([part, count]) => (count > 1 ? `${count} × ${part}` : part)).join(' · ');
}

// media-analyzer gives rates as fractions such as "50/1" or "30000/1001".
export function formatFraction(value) {
  const match = /^(\d+)\/(\d+)$/.exec(String(value));
  if (!match || Number(match[2]) === 0) return String(value);
  return numberFormat.format(Number(match[1]) / Number(match[2]));
}

export function fileName(path) {
  if (!path) return '';
  const parts = String(path).split('/');
  return parts[parts.length - 1] || String(path);
}
