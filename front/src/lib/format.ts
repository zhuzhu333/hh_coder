/** Small date/time formatting helpers (client-side display only). */

function toDate(value?: string | number | null): Date | null {
  if (value === null || value === undefined || value === '') {
    return null;
  }
  if (typeof value === 'number') {
    const d = new Date(value);
    return Number.isNaN(d.getTime()) ? null : d;
  }
  let text = String(value).trim();
  // Accept `2026-12-25 01:02:03` in addition to ISO-8601.
  if (/^\d{4}-\d{2}-\d{2} \d{2}:\d{2}/.test(text)) {
    text = text.replace(' ', 'T');
  }
  const d = new Date(text);
  return Number.isNaN(d.getTime()) ? null : d;
}

const pad = (value: number) => String(value).padStart(2, '0');

export function formatDateTime(value?: string | number | null, fallback = '—'): string {
  const date = toDate(value);
  if (!date) {
    return fallback;
  }
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`;
}

export function formatClockTime(value?: string | number | null, fallback = ''): string {
  const date = toDate(value);
  if (!date) {
    return fallback;
  }
  return `${pad(date.getHours())}:${pad(date.getMinutes())}:${pad(date.getSeconds())}`;
}

export function formatRelativeTime(value?: string | number | null, now: number = Date.now(), fallback = '—'): string {
  const date = toDate(value);
  if (!date) {
    return fallback;
  }
  const diffMs = now - date.getTime();
  if (diffMs < 0) {
    return formatDateTime(value, fallback);
  }
  const seconds = Math.floor(diffMs / 1000);
  if (seconds < 60) {
    return '刚刚';
  }
  const minutes = Math.floor(seconds / 60);
  if (minutes < 60) {
    return `${minutes} 分钟前`;
  }
  const hours = Math.floor(minutes / 60);
  if (hours < 24) {
    return `${hours} 小时前`;
  }
  const days = Math.floor(hours / 24);
  if (days < 7) {
    return `${days} 天前`;
  }
  return formatDateTime(value, fallback);
}

export function formatBytes(bytes?: number | null, fallback = '—'): string {
  if (bytes === null || bytes === undefined || !Number.isFinite(bytes)) {
    return fallback;
  }
  if (bytes < 1024) {
    return `${bytes} B`;
  }
  if (bytes < 1024 * 1024) {
    return `${(bytes / 1024).toFixed(1)} KB`;
  }
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
}

export function formatDuration(ms?: number | null): string {
  if (ms === null || ms === undefined || !Number.isFinite(ms) || ms < 0) {
    return '';
  }
  if (ms < 1000) {
    return `${Math.round(ms)}ms`;
  }
  if (ms < 60_000) {
    return `${(ms / 1000).toFixed(1)}s`;
  }
  const totalSeconds = Math.round(ms / 1000);
  return `${Math.floor(totalSeconds / 60)}m${pad(totalSeconds % 60)}s`;
}

/** Deterministic accent gradient for an app cover, derived from its id/name. */
export function coverGradient(seed: string): string {
  const palettes = [
    ['#f6d5c3', '#e98a63', '#7c3f2a'],
    ['#d9e4f5', '#7b9fd4', '#2f4668'],
    ['#e6e0f5', '#a08bd8', '#443469'],
    ['#d8efe6', '#6cbfa0', '#1f5544'],
    ['#f7e7c4', '#e0b45c', '#6b4a14'],
    ['#f3d8e2', '#d98aa5', '#6d2f45'],
    ['#d6e9ef', '#6fb3c4', '#1d4e5c'],
  ];
  let hash = 0;
  for (let i = 0; i < seed.length; i += 1) {
    hash = (hash * 31 + seed.charCodeAt(i)) % 9973;
  }
  const [a, b, c] = palettes[hash % palettes.length];
  return `linear-gradient(135deg, ${a} 0%, ${b} 58%, ${c} 100%)`;
}

/** First visible character of an app name, used on the cover. */
export function initialOf(name?: string | null): string {
  const trimmed = (name ?? '').trim();
  if (!trimmed) {
    return 'A';
  }
  return Array.from(trimmed)[0].toUpperCase();
}
