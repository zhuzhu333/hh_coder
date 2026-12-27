import { vi } from 'vitest';

/**
 * Test double for `next/navigation` (aliased in vitest.config.ts). Tests import
 * `routerMock` / `pathnameMock` from `@/test/mocks/next-navigation` to inspect
 * redirects and navigations.
 */
export const routerMock = {
  push: vi.fn(),
  replace: vi.fn(),
  refresh: vi.fn(),
  back: vi.fn(),
  forward: vi.fn(),
  prefetch: vi.fn(),
};

export const pathnameMock = {
  current: '/console/apps',
};

export function useRouter() {
  return routerMock;
}

export function usePathname() {
  return pathnameMock.current;
}

export function useSearchParams() {
  return new URLSearchParams();
}

export function useParams() {
  return {};
}

export function redirect(url: string): never {
  routerMock.replace(url);
  throw new Error(`NEXT_REDIRECT:${url}`);
}

export function notFound(): never {
  throw new Error('NEXT_NOT_FOUND');
}
