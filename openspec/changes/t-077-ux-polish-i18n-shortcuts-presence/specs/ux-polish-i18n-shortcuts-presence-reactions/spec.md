# Spec Delta

## Purpose

Delivers bilingual Vietnamese/English localization, input-safe global keyboard shortcuts, authorized STOMP realtime board collaborator presence, and emoji reactions on task comments across DevFlow.

## ADDED Requirements

### Requirement: Users switch interface language between Vietnamese and English with persistence
The frontend SHALL provide a typed i18n provider supporting `vi` (default) and `en` locales, persisting selection in `localStorage`, synchronizing `document.documentElement.lang`, and rendering localized navigation, board controls, view switchers, modal labels, and status messages via a top-bar switcher.

#### Scenario: Switching locale from Vietnamese to English updates UI immediately and persists across reloads
- **WHEN** a user clicks the language toggle in `BoardTopBar` to switch from `vi` to `en` and reloads the page
- **THEN** key navigation, board controls, and modal labels render in English immediately, `document.documentElement.lang` updates to `en`, and the `en` locale persists after reload

#### Scenario: Invalid stored locale or unavailable storage falls back cleanly to Vietnamese
- **WHEN** `localStorage` contains an unrecognized locale value or throws a storage access error
- **THEN** the provider falls back safely to `vi` without crashing or leaking missing translation keys

### Requirement: Global keyboard shortcuts accelerate navigation without hijacking text entry
`BoardPage` SHALL support global keyboard shortcuts (`n` create task, `/` focus board search, `1`–`4` switch views, `?` open shortcut help, `Escape` close help) while strictly ignoring shortcut keys whenever focus is inside `<input>`, `<textarea>`, `<select>`, `[contenteditable]`, an open modal dialog, or when `Ctrl`/`Meta`/`Alt` modifiers are active.

#### Scenario: Pressing board shortcuts triggers actions and opens the shortcuts help modal
- **WHEN** a member on an active board with focus outside form controls presses `/`, `2`, `n`, or `?`
- **THEN** `/` focuses board search, `2` switches to List view, `n` opens `CreateTaskModal`, and `?` opens `KeyboardShortcutsHelpModal` (dismissible via `Escape`)

#### Scenario: Typing inside inputs, textareas, or modals never triggers global shortcuts
- **WHEN** a user types `n`, `/`, `1`, or `?` inside a search box, comment textarea, or `TaskDetailModal`
- **THEN** the characters enter the active field normally and no global board shortcut executes

### Requirement: Authorized board members view realtime collaborator presence over STOMP
The backend SHALL authorize `/topic/boards/{boardId}/presence` and `GET /api/v1/boards/{boardId}/presence` strictly for current workspace members, deriving active presence from server-verified STOMP sessions on subscribe, unsubscribe, and disconnect. The UI SHALL display connected collaborator avatars and realtime connection state cleanly.

#### Scenario: Subscribing to a board updates collaborator presence realtime across members
- **WHEN** Member A and Member B subscribe to `/topic/boards/{boardId}/presence` and Member B disconnects
- **THEN** both clients observe Member B joining realtime and disappearing promptly upon unsubscribe or disconnect, with multi-tab sessions deduplicated per user

#### Scenario: Non-members cannot subscribe to or query board presence
- **WHEN** an unauthenticated client or non-member attempts to subscribe to `/topic/boards/{boardId}/presence` or call `GET /api/v1/boards/{boardId}/presence`
- **THEN** STOMP rejects with `ACCESS_DENIED` (or `AUTH_REQUIRED`), REST returns generic `404`, and no presence identities are leaked

### Requirement: Board members add, toggle, and view emoji reactions on task comments
Board members SHALL toggle allowlisted emoji reactions (`THUMBS_UP`, `HEART`, `LAUGH`, `HOORAY`, `ROCKET`, `EYES`) on comments of active tasks via `POST` and `DELETE /api/v1/tasks/{taskId}/comments/{commentId}/reactions`. `TaskCommentResponse` SHALL return batch-aggregated reaction counts and `reactedByMe` flags, emit STOMP `CARD_UPDATED`, and delete user reactions on GDPR user deletion.

#### Scenario: Toggling reactions updates comment counts and syncs across clients
- **WHEN** a member adds `THUMBS_UP` to a task comment, sees count increment with `reactedByMe: true`, and removes it
- **THEN** the database enforces uniqueness per `(comment_id, user_id, emoji)`, responses reflect accurate counts, and STOMP notifies open clients

#### Scenario: Invalid emoji token, archived task, rate limit, or foreign comment is rejected
- **WHEN** a caller submits an unlisted emoji token, reacts on an archived board/task, exceeds rate limits, or targets a foreign workspace comment
- **THEN** the API returns safe RFC 7807 `ProblemDetail` (`400`, `409`, `429` with `Retry-After`, or generic `404`) without mutating reactions
