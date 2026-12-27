import { describe, expect, it } from 'vitest';
import { resolvePreviewUrl, samePreviewOrigin } from '@/lib/preview';

describe('resolvePreviewUrl', () => {
  it('rebuilds a loopback preview URL with the current platform hostname and the stable port', () => {
    expect(resolvePreviewUrl({ url: 'http://127.0.0.1:20001', port: 20001 }, 'localhost')).toBe('http://localhost:20001');
    expect(resolvePreviewUrl({ url: 'http://127.0.0.1:20001', port: 20001 }, '127.0.0.1')).toBe('http://127.0.0.1:20001');
    expect(resolvePreviewUrl({ url: 'http://127.0.0.1:20001', port: 20001 }, '192.168.1.20')).toBe('http://192.168.1.20:20001');
    expect(resolvePreviewUrl({ url: 'http://localhost:20005', port: 20005 }, '127.0.0.1')).toBe('http://127.0.0.1:20005');
  });

  it('keeps a configured non-loopback preview host verbatim', () => {
    expect(resolvePreviewUrl({ url: 'https://preview.example.com/apps/1', port: 20001 }, 'localhost')).toBe(
      'https://preview.example.com/apps/1',
    );
    expect(resolvePreviewUrl({ url: 'http://preview.internal:30000', port: null }, '127.0.0.1')).toBe(
      'http://preview.internal:30000',
    );
  });

  it('falls back to the port when the backend did not return a URL', () => {
    expect(resolvePreviewUrl({ url: '', port: 20002 }, 'localhost')).toBe('http://localhost:20002');
  });

  it('uses the backend URL when the port is missing but the URL is loopback', () => {
    expect(resolvePreviewUrl({ url: 'http://127.0.0.1:20003', port: null }, '127.0.0.1')).toBe('http://127.0.0.1:20003');
  });

  it('returns null when neither URL nor port is available', () => {
    expect(resolvePreviewUrl(null)).toBeNull();
    expect(resolvePreviewUrl(undefined)).toBeNull();
    expect(resolvePreviewUrl({ url: '', port: null }, 'localhost')).toBeNull();
  });

  it('never appends platform credentials to the preview URL', () => {
    const url = resolvePreviewUrl({ url: 'http://127.0.0.1:20001', port: 20001 }, 'localhost');
    expect(url).toBe('http://localhost:20001');
    expect(url).not.toContain('satoken');
    expect(url).not.toContain('token');
  });

  it('compares preview origins', () => {
    expect(samePreviewOrigin('http://localhost:20001', 'http://localhost:20001/page')).toBe(true);
    expect(samePreviewOrigin('http://localhost:20001', 'http://localhost:20002')).toBe(false);
    expect(samePreviewOrigin(null, null)).toBe(true);
    expect(samePreviewOrigin(null, 'http://localhost:20001')).toBe(false);
  });
});
