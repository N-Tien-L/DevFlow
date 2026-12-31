# DevFlow web client

React 19 and TypeScript with Vite, ESLint and Vitest. For the full stack, follow the [split demo](../README.md#quick-start-local).

For development with the comparison backend running on port 8080, use Node.js 22 and run these commands from `frontend/`.

```bash
npm ci
npm run dev
```

[Vite](vite.config.ts) proxies `/api`, `/ws`, `/sse` and `/mcp` to localhost on port 8080. The split demo serves its own web build over HTTPS.
Run `npm run lint && npm test && npm run build` before opening a PR.

## Board configuration

The board uses the authenticated `/api/v1` endpoints. Task mutations are protected by the JWT session, workspace membership checks and per-user rate limiting, so no Turnstile key is needed for the board. Turnstile is reserved for the public auth forms (register, login, resend verification).
