import { fileURLToPath } from 'node:url';
import react from '@vitejs/plugin-react';
import { defineConfig } from 'vitest/config';

const fromRoot = (relativePath: string) => fileURLToPath(new URL(relativePath, import.meta.url));

/**
 * Vitest is only used for unit/component tests (jsdom + React Testing Library).
 * The production build is Next.js (`next build`); Vite is a test toolchain
 * dependency only and never ships to the browser.
 *
 * `next/navigation` and `next/link` are aliased to lightweight test doubles so
 * components can be rendered without the Next.js app router runtime.
 */
export default defineConfig({
  plugins: [react()],
  resolve: {
    alias: [
      { find: /^next\/navigation$/, replacement: fromRoot('./src/test/mocks/next-navigation.tsx') },
      { find: /^next\/link$/, replacement: fromRoot('./src/test/mocks/next-link.tsx') },
      { find: /^@\/(.*)$/, replacement: fromRoot('./src/$1') },
    ],
  },
  test: {
    environment: 'jsdom',
    globals: false,
    setupFiles: ['./src/test/setup.ts'],
    include: ['src/**/*.test.{ts,tsx}'],
    css: false,
    restoreMocks: true,
    clearMocks: true,
  },
});
