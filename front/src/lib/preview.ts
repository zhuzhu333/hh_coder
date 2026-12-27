import type { PreviewVO } from '@/api/app';

/**
 * Minimal shape accepted by `resolvePreviewUrl`: both the app `PreviewVO`
 * (`url: string`) and the template `AppTemplatePreviewVO` (`url: string | null`)
 * are assignable. `resolvePreviewUrl` already treats a falsy URL as "no URL".
 */
export type PreviewLike = {
  url: string | null;
  port: number | null;
  status?: string;
};

function isLoopbackHost(hostname: string): boolean {
  const host = hostname.toLowerCase();
  return host === '127.0.0.1' || host === 'localhost' || host === '::1' || host === '[::1]' || host === '0.0.0.0';
}

function currentHostname(): string {
  if (typeof window !== 'undefined' && window.location?.hostname) {
    return window.location.hostname;
  }
  return '127.0.0.1';
}

/**
 * Resolve the iframe preview URL.
 *
 * Backend contract: `preview.url` is `http://127.0.0.1:{port}` unless a
 * `hh.app.preview-host` is configured, in which case it points at that host.
 * Locally we prefer the current platform hostname + the stable preview port so
 * that `http://localhost:3000` previews `http://localhost:{port}` (still a
 * different origin); a configured non-loopback host is used verbatim.
 *
 * The preview URL never carries `satoken` or any platform credential.
 */
export function resolvePreviewUrl(preview: PreviewLike | null | undefined, hostname?: string): string | null {
  if (!preview) {
    return null;
  }
  const host = hostname || currentHostname();

  if (preview.url) {
    let parsed: URL | null = null;
    try {
      parsed = new URL(preview.url);
    } catch {
      parsed = null;
    }
    if (parsed) {
      if (!isLoopbackHost(parsed.hostname)) {
        // Explicit preview host (e.g. preview gateway): use as-is.
        return preview.url;
      }
      const port = preview.port ?? (parsed.port ? Number(parsed.port) : null);
      if (port) {
        return `${parsed.protocol}//${host}:${port}`;
      }
      return preview.url;
    }
  }

  if (preview.port) {
    return `http://${host}:${preview.port}`;
  }
  return null;
}

export type PreviewOverlayState = 'STARTING' | 'ERROR' | 'STOPPED' | 'LOADING' | null;

/**
 * Derive which overlay (if any) covers the preview iframe.
 * - `ERROR` / `STOPPED` / `STARTING` come from the backend preview status.
 * - `LOADING` covers the gap between RUNNING and the iframe `load` event.
 * - `null` means the iframe is showing the live preview.
 */
export function previewOverlayState(
  preview: Pick<PreviewVO, 'status'> | null | undefined,
  hasUrl: boolean,
  iframeLoaded: boolean,
): PreviewOverlayState {
  if (!preview) {
    return 'LOADING';
  }
  switch (preview.status) {
    case 'ERROR':
      return 'ERROR';
    case 'STOPPED':
      return 'STOPPED';
    case 'STARTING':
      return 'STARTING';
    case 'RUNNING':
      return hasUrl && !iframeLoaded ? 'LOADING' : hasUrl ? null : 'STOPPED';
    default:
      return hasUrl && !iframeLoaded ? 'LOADING' : null;
  }
}

/** True when two preview URLs share the same origin (used to avoid needless iframe reloads). */
export function samePreviewOrigin(a: string | null, b: string | null): boolean {
  if (!a || !b) {
    return a === b;
  }
  try {
    return new URL(a).origin === new URL(b).origin;
  } catch {
    return a === b;
  }
}
