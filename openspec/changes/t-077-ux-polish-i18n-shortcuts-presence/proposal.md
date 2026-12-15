# Proposal: T-077 — Frontend UX Polish (i18n VI/EN, Keyboard Shortcuts, Realtime Presence & Comment Reactions)

## Why

DevFlow's core Kanban, Sprint, Automation, Custom Field, and Export workflows are currently hard-coded in Vietnamese, lack power-user keyboard navigation, give no visibility into which teammates are viewing the same board concurrently, and require full text comments even for quick acknowledgments. Adding bilingual VI/EN localization, safe global keyboard shortcuts, authorized STOMP realtime presence, and comment emoji reactions brings the workspace to production SaaS polish.

## What Changes

- Add typed bilingual **i18n (`vi` / `en`)** infrastructure (`I18nProvider`, `useI18n`, structured `vi` & `en` catalogs, `localStorage` persistence, `<html lang>` sync) and a top-bar language toggle switching shell, board, modal, backlog, reports, and automation UI seamlessly.
- Add **Global Keyboard Shortcuts** (`useBoardShortcuts` + accessible `KeyboardShortcutsHelpModal`) for quick actions (`n` new task, `/` focus filter search, `1`–`4` switch board views, `?` shortcuts cheat sheet, `Escape` dismiss), strictly suppressing shortcuts whenever focus is inside editable controls (`input`, `textarea`, `select`, `contenteditable`) or when modifier keys are pressed.
- Add **Authorized Realtime Board Presence** via STOMP (`/topic/boards/{boardId}/presence` + `GET /api/v1/boards/{boardId}/presence`): server-derived from `AuthenticatedSession` on authorized STOMP subscribe/unsubscribe/disconnect events (zero spoofable client payloads), rendered as a live avatar stack with connection state in `BoardTopBar` / board header.
- Add **Task Comment Emoji Reactions** (`task_comment_reactions` table + `POST`/`DELETE /api/v1/tasks/{taskId}/comments/{commentId}/reactions` with strict allowlisted emoji tokens, aggregated in batch on `TaskCommentResponse`, STOMP `CARD_UPDATED` broadcast, GDPR user cleanup, and reaction chips in `TaskDetailModal`).

## Capabilities

### New Capabilities
- `ux-polish-i18n-shortcuts-presence-reactions`: Bilingual VI/EN localization, input-safe global keyboard shortcuts, authorized STOMP realtime board presence, and task comment emoji reactions.

### Modified Capabilities
- None. Existing board, comment, and STOMP mutation topics remain fully backward-compatible.

## Impact

- **Backend:** `:board-api` (presence & comment reaction DTOs, additive `reactions` on `TaskCommentResponse`), `:board-impl` (Flyway migration, `TaskCommentReactionEntity`/`Repository`, `TaskCommentReactionService`/`Controller`, `BoardPresenceService`/`Controller`, `BoardStompAuthorizationInterceptor` `/presence` topic support, `TaskCommentService` batch reaction enrichment, `AccountCleanupProcessor` GDPR cleanup, `TaskRequestSizeLimitFilter`, `BoardJacksonConfiguration`), `:app` (H2 + Testcontainers PostgreSQL 17 + STOMP presence authorization integration tests).
- **Frontend:** `src/i18n/` (`I18nProvider.tsx`, `messages.vi.ts`, `messages.en.ts`), `src/hooks/useBoardShortcuts.ts`, `BoardPresenceBar.tsx`, `KeyboardShortcutsHelpModal.tsx`, `CommentReactionsBar.tsx`, updates across `BoardTopBar.tsx`, `BoardPage.tsx`, `TaskDetailModal.tsx`, `boardApi.ts`, and Vitest coverage.
- **Database:** One append-only Board-owned Flyway migration (next free number) adding `task_comment_reactions`.
