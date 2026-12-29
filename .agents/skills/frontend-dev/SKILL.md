---
name: frontend-dev
description: DevFlow frontend rules and commands (React 19, TypeScript 5.8, Vite 6, Tailwind 4, React Router 7, zustand, STOMP realtime, vitest). Use before adding or changing anything under frontend/ - pages, components, API clients, stores, realtime sync, tests - or when running npm scripts. Covers the project's folder layout, ProblemDetail error handling, auth and Turnstile, realtime patterns and the fast test commands. For visual design and UI flows, the frontend-delivery skill leads; this skill holds the DevFlow-specific code rules.
---

# DevFlow frontend

## Commands (run in `frontend/`)

| Goal | Command |
|---|---|
| Dev server (proxies `/api` and WebSocket to :8080) | `npm run dev` (port 5173) |
| One test file | `npx vitest run src/api/problemDetail.test.ts` |
| All tests | `npm test` |
| Lint (also runs per edited file through a hook) | `npm run lint` |
| Type-check and build (the CI gate) | `npm run build` |

CI runs `npm ci && npm run lint && npm test && npm run build`. Run all four before a PR.
The same four steps run on Node 22 (as CI) in a container with `docker compose -f docker-compose.test.yml run --rm frontend-check` from the repo root, which keeps its own `node_modules` volume. Use it when the host Node differs: Node 25+ ships a global `localStorage` that hides jsdom's and fails storage tests.

## Layout (actual)

```
src/
├── api/         # one client per backend area (authApi, boardApi, gitciApi, aiApi, ...), plus problemDetail.ts and retryDelay.ts
├── auth/        # AuthProvider, session/return-to logic, validation, token-in-URL handling
├── board/       # board mutations and the sync coordinator
├── realtime/    # STOMP message types (boardMutation.ts)
├── hooks/       # useBoardSync, useNotificationSync, useChatWebSocket, useTurnstile, ...
├── i18n/        # I18nProvider, messages.vi.ts, messages.en.ts
├── stores/      # zustand stores (notificationStore, taskPullRequestCache)
├── components/  # account/, auth/, board/, chat/, common/, layout/, notification/, search/, ChatPanel
└── pages/       # route-level screens
```

Tests sit next to the file: `foo.ts` gets `foo.test.ts` (vitest + jsdom).

## Rules

- **API calls**: relative `/api/v1/...` only. Parse responses with `readJsonResponse` and errors with `parseProblemDetail` from `api/problemDetail.ts`. Branch on `problemCode(...)` and `fieldErrors(...)`, never on message text. Honour `Retry-After` through `retryAfterSeconds`.
- **Cancellation**: API functions take an `AbortSignal`. Effects abort on unmount, and dropdown or polling fetches must not loop (see commit 13e068d).
- **Auth**: session state comes from `AuthProvider`. Clear per-user stores on logout or user switch, as `notificationStore` does. Public forms (register, login, resend, forgot password) need Turnstile through `useTurnstile`.
- **Realtime**: board and notification updates arrive over STOMP (`@stomp/stompjs`) through `useBoardSync` / `useNotificationSync`. Apply server events idempotently, because optimistic updates and server echoes both arrive.
- **State**: use zustand for cross-component state and local `useState` otherwise. No new state library.
- **Text**: the UI is in Vietnamese (default) and English. Put every new user-facing string in `i18n/messages.vi.ts` and `i18n/messages.en.ts` and read it through `useI18n()`. The Vietnamese file defines `MessageKey`, so a key missing in English fails `npm run build`.
- **Styling**: Tailwind 4 utilities and `clsx`. Keep the existing component look, in both dark and light themes.
- **Types**: mirror backend DTO records exactly, including nullability. No `any`.

## Done means

AGENTS.md Section 4 checklist passes; lint, tests and build are green. UI changes are checked in a real browser at desktop and mobile widths, with the Playwright plugin or another browser tool. If none is available, say that the check was not done.
