import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'

// `process` is available in the Vite config (Node), but we avoid adding @types/node
// just for this. Declaring the minimal shape keeps tsc -b happy without extra deps.
declare const process: { env: Record<string, string | undefined> }

// Inside the HH Coder App Runtime the dev server always listens on container port
// 5173, while the host maps a per-app stable preview port (20000-20999) to it.
// VITE_HMR_PORT carries that host port so the browser's HMR WebSocket connects to
// <host preview port> instead of the container-internal 5173.
const hmrPortRaw = process.env.VITE_HMR_PORT
const hmrClientPort =
  hmrPortRaw && /^\d+$/.test(hmrPortRaw) ? Number(hmrPortRaw) : undefined
// The platform injects HH_PREVIEW_HMR=off in public preview mode (the app is
// served through a gateway subdomain rather than a direct loopback port).
const hmrDisabled = (process.env.HH_PREVIEW_HMR ?? '').trim().toLowerCase() === 'off'

export default defineConfig({
  plugins: [react()],
  server: {
    host: '0.0.0.0',
    port: 5173,
    strictPort: true,
    // The runtime is reached through 127.0.0.1:<mapped port> and, on remote/LAN
    // setups, arbitrary host names; allow Vite's dev server to answer them.
    allowedHosts: true,
    hmr: hmrDisabled ? false : hmrClientPort ? { clientPort: hmrClientPort } : undefined,
    // Docker Desktop bind mounts (Windows/macOS) and cross-container writes do not
    // always deliver inotify events; polling keeps HMR reliable in the sandbox.
    watch: {
      ignored: ['**/node_modules/**', '**/dist/**', '**/.git/**'],
      usePolling: true,
      interval: 300,
    },
  },
  preview: {
    host: '0.0.0.0',
    port: 5173,
  },
})
