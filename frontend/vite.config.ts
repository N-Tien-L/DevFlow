import { defineConfig } from 'vitest/config';
import react from '@vitejs/plugin-react';
import tailwindcss from '@tailwindcss/vite';

// Same policy nginx sends: one-time tokens in /verify-email, /invitations/accept and /reset-password URLs must never
// reach Referer. The <meta> in index.html cannot cover the dev client Vite injects ahead of it.
const securityHeaders = { 'Referrer-Policy': 'no-referrer' };

export default defineConfig({
  plugins: [react(), tailwindcss()],
  // Tests start in the default build, whatever the shell exports. Those about the split build stub the flag.
  test: { setupFiles: ['./src/test/setup.ts'], env: { VITE_SPLIT_STACK: '' } },
  preview: { headers: securityHeaders },
  server: {
    headers: securityHeaders,
    proxy: {
      '/api': 'http://localhost:8080',
      '/ws': { target: 'ws://localhost:8080', ws: true },
      '/sse': 'http://localhost:8080',
      '/mcp': 'http://localhost:8080',
      // No /actuator: it lives on the backend's internal management port (8081) and is never proxied (T-050).
    },
  },
});
