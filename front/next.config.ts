import type { NextConfig } from 'next';

/**
 * Spring Boot backend origin. All same-origin `/api/hh/**` calls from the
 * browser are proxied here (see README). The app-run SSE endpoint is handled
 * by a streaming Route Handler instead of the rewrite (see
 * `src/app/api/hh/apps/[appId]/runs/[runId]/events/route.ts`).
 */
const BACKEND_ORIGIN = process.env.HH_BACKEND_ORIGIN ?? 'http://127.0.0.1:9090';

const nextConfig: NextConfig = {
  reactStrictMode: true,
  poweredByHeader: false,
  async rewrites() {
    return {
      // `beforeFiles` runs before filesystem routes; it is intentionally empty
      // so the streaming SSE Route Handler is never shadowed.
      beforeFiles: [],
      // Regular REST endpoints are proxied to Spring Boot. `afterFiles`
      // rewrites are evaluated before dynamic app routes, so this pattern must
      // not match the SSE events route; the negative lookahead below excludes
      // `/api/hh/apps/:appId/runs/:runId/events` and keeps it on the Route
      // Handler (see the route handler at `src/app/api/hh/apps/.../events`).
      afterFiles: [
        {
          source: '/api/hh/:path((?!apps/[^/]+/runs/[^/]+/events$).*)',
          destination: `${BACKEND_ORIGIN}/api/hh/:path`,
        },
      ],
      fallback: [],
    };
  },
};

export default nextConfig;
