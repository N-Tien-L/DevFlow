# Design

## Context

See `proposal.md` for motivation. DevFlow already authenticates STOMP sessions into `AuthenticatedSession` (`StompAuthenticationInterceptor`) and enforces board-scoped subscription authorization in `BoardStompAuthorizationInterceptor` (`BoardSubscriptionRegistry`). Comments live in `task_comments` (`TaskCommentService` / `TaskCommentController`) and render inside `TaskDetailModal.tsx`. Frontend strings are currently inline Vietnamese literals across pages and components.

## Goals / Non-Goals

**Goals:**
- Keep i18n zero-dependency, strictly TypeScript-typed (`MessageKey` checked at compile time so missing EN/VI keys fail `tsc -b`!), and backward-compatible with existing Vietnamese default tests.
- Keep global keyboard shortcuts rock-solid against accidental triggers inside inputs, textareas, selects, contenteditable elements, IME composition (`event.isComposing`), and open `<dialog>` modals.
- Derive realtime presence purely server-side from verified STOMP subscribe/unsubscribe/disconnect lifecycle (zero client-spoofable presence payloads) and fail closed on non-members.
- Keep comment reactions strictly allowlisted, deduplicated via DB unique constraint, batch-loaded with zero N+1 queries, and GDPR-cleaned on user deletion.

**Non-Goals:**
- Server-side locale persistence in user profile DB or translating user-generated content (task titles/comments).
- Live cursor/caret tracking or collaborative rich-text CRDT editing.
- Custom uploaded guild/workspace emoji images.

## Decisions

### D1. Typed zero-dependency i18n (`vi` / `en`)

Add `frontend/src/i18n/` (`types.ts`, `messages.vi.ts`, `messages.en.ts`, `I18nProvider.tsx`):
- `Locale = 'vi' | 'en'`, default `'vi'` (preserving 100% compatibility with existing Vitest suites that expect Vietnamese UI by default!).
- `messages.en.ts` satisfies `Record<MessageKey, string>` derived from `typeof messagesVi`, guaranteeing 100% key parity at TypeScript compile time.
- Supports lightweight `{param}` interpolation (`t('board.selectedCount', { count })`) and safe `localStorage` read/write wrapped in `try/catch`.
- Mount `<I18nProvider>` at the root in `App.tsx` (and export a safe default context value in `useI18n()` so isolated component unit tests rendered without `<I18nProvider>` default cleanly to `'vi'`!).
- Add an accessible `VI / EN` switcher control in `BoardTopBar` and localize top bar, board sub-nav, view switcher, filter bar, shortcuts modal, presence bar, comment reactions, and core board/page headings & actions.

### D2. Input-safe global keyboard shortcuts

Add `frontend/src/hooks/useBoardShortcuts.ts` and `frontend/src/components/board/KeyboardShortcutsHelpModal.tsx`:
- Ignore `keydown` whenever `event.defaultPrevented`, `event.isComposing`, `event.ctrlKey || event.metaKey || event.altKey`, target (or `document.activeElement`) is `INPUT`/`TEXTAREA`/`SELECT`/contentEditable/role=`textbox`/`combobox`, or any `<dialog open>` / modal overlay is currently open (except `Escape` closing the shortcut help modal itself).
- Supported shortcuts on `BoardPage`: `n` (open Create Task modal if active board & not archived), `/` (preventDefault + focus board search input), `1` (Kanban), `2` (List), `3` (Timeline), `4` (Calendar), `?` (toggle `KeyboardShortcutsHelpModal`), `Escape` (close `KeyboardShortcutsHelpModal`).

### D3. Server-verified STOMP board presence

Extend `BoardStompAuthorizationInterceptor` and add `BoardPresenceService` + `BoardPresenceController`:
- Recognize both `/topic/boards/{boardId}` and `/topic/boards/{boardId}/presence` in `BoardStompAuthorizationInterceptor` using the identical fail-closed membership check (`boardRepository.findWorkspaceIdByBoardId(boardId)` + `permissionService.isMember(identity.userId(), workspaceId)`).
- Keep `authorizeBoardSend` fail-closed (clients NEVER `SEND` presence updates; presence is derived strictly from server-authenticated `SUBSCRIBE`, `UNSUBSCRIBE`, and `DISCONNECT` / session close!).
- `BoardPresenceService` maintains lock-free `ConcurrentHashMap<UUID, ConcurrentHashMap<UUID, Set<String>>>` (`boardId -> userId -> sessionIds`) plus `sessionId -> Set<PresenceEntry>` for O(1) disconnect cleanup (no `synchronized` blocking I/O — T-050 compliant!).
- Broadcast compact `BoardPresenceSnapshot { boardId, activeUserIds, memberCount, updatedAt }` to `/topic/boards/{boardId}/presence` after register/unregister when the board's active user set changes, and serve `GET /api/v1/boards/{boardId}/presence` (JWT + membership verified -> generic `404` for outsiders) for initial snapshot hydration on mount/reconnect.
- Frontend `BoardPresenceBar.tsx` subscribes to `/topic/boards/{boardId}/presence` over the existing STOMP client, reconciles against `GET /presence` on connect/reconnect, resolves display names & avatars via loaded workspace `members`, shows up to 5 overlapping avatars + `+N` overflow tooltip + connection status indicator, and cleans up cleanly on unmount/`boardId` switch.

### D4. Comment emoji reactions

Add Board-owned `task_comment_reactions (id UUID PRIMARY KEY, comment_id UUID NOT NULL REFERENCES task_comments(id) ON DELETE CASCADE, user_id UUID NOT NULL, emoji VARCHAR(32) NOT NULL, created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP, CONSTRAINT uq_task_comment_reaction UNIQUE (comment_id, user_id, emoji), CONSTRAINT ck_task_comment_reactions_emoji CHECK (emoji IN ('THUMBS_UP', 'HEART', 'LAUGH', 'HOORAY', 'ROCKET', 'EYES')))` + lookup index `(comment_id, emoji)` and cleanup index `(user_id)`.
- Public enum `CommentReactionEmoji` (`THUMBS_UP`, `HEART`, `LAUGH`, `HOORAY`, `ROCKET`, `EYES`) in `:board-api` (Jackson-free; strict string-only deserializer in `BoardJacksonConfiguration`).
- Endpoints:
  - `POST /api/v1/tasks/{taskId}/comments/{commentId}/reactions` (`{ emoji }`): acquires Board write lock (`findByIdForUpdate`, 6s timeout), verifies membership & active board/task & comment belongs to task, inserts if absent (idempotent `200`/`201`) or returns updated comment reaction summary, records Micrometer `devflow.board.comment_reactions{action=add,outcome}`, and broadcasts `CARD_UPDATED` (`changedFields: ["commentReactions"]`, `refresh: [TASK_DETAIL]`) after commit.
  - `DELETE /api/v1/tasks/{taskId}/comments/{commentId}/reactions/{emoji}`: removes caller's reaction cleanly (`200` with updated summary), broadcasts `CARD_UPDATED` if removed.
- `TaskCommentService` enriches `TaskCommentResponse` with `List<CommentReactionSummary>` (`emoji`, `count`, `reactedByMe`) in ONE batch query per comment page (zero N+1!), keeping backward-compatible overloaded constructor on `TaskCommentResponse`.
- GDPR: `AccountCleanupProcessor` (`USER` kind) executes `commentReactionRepository.deleteByUserId(subject)` (and `BoardManagementService.deleteBoard` cleans reactions explicitly for H2 parity alongside Postgres cascade).

### D5. Security, Observability, Resilience

- **Security:** Fail-closed STOMP `/presence` authorization; generic `404` on foreign boards/tasks/comments; strict allowlisted emoji enum; `TaskRequestSizeLimitFilter` covers `POST /api/v1/tasks/{taskId}/comments/{commentId}/reactions`; `TaskMutationRequestGuard` rate limiting (`429` + `Retry-After`); zero PII/comment text in logs.
- **Observability:** Micrometer counters `devflow.board.presence.events{action}` and `devflow.board.comment_reactions{action,outcome}`.
- **Resilience:** Bounded 6s write TX timeouts, lock-free presence maps, graceful STOMP reconnect resync, T-050 virtual-thread safe.

## Risks / Trade-offs

- **Existing Vitest tests asserting Vietnamese text** -> Default locale stays `'vi'` and `useI18n()` safely falls back to `'vi'` when rendered without `<I18nProvider>`, ensuring zero breakage across all 500+ existing frontend tests while enabling full EN switching.
- **Multi-instance presence** -> In-memory `ConcurrentHashMap` matches DevFlow's existing in-memory Spring SimpleBroker and `BoardSubscriptionRegistry` architecture cleanly; documented as single-broker scope matching ARCHITECTURE.md Section 5.

## Migration Plan

Apply append-only Flyway migration adding `task_comment_reactions`, deploy backend with `/topic/boards/{boardId}/presence` authorization and reaction endpoints, then deploy frontend i18n, keyboard shortcuts, presence bar, and comment reactions. Rollback leaves the additive table unused without breaking prior features.
