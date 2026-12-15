# Direction C follow-up audit

Run the [local preview](../../frontend/demo/README.md) after building the frontend. Its data is synthetic. The older A/B/C prototypes are retained for design history.

| Surface | Regression or gap | Verification |
| --- | --- | --- |
| Authentication and workspace | Narrow layouts, member confirmation and repository control focus | Navigate the seven public routes including missing/expired link states. Open workspace list, creation, members and repository screens. Verify the sample repository card appears. Unit tests cover restoring focus on secret dismissal. |
| Account | Invalid notification preferences could blank the account page | Load preferences, preview digest, reject malformed responses and check recovery. Confirm token revocation names the selected token. |
| Board | Short screens obscured controls in export and editing. Missing data crashed archive and comment panels. | Open the board index and a board. Inspect list, Kanban, timeline and calendar, open tools, archive, labels, custom fields, settings, progress, task creation, detail and PR checks. Check keyboard scrolling and return focus. |
| Planning | Low contrast, missing template and recurring examples, unknown execution status | Open personal work, backlog, reports, automation and both additional automation tabs. Verify unknown statuses keep rules visible. |
| Global controls | Nested routes could select the wrong chat context. Sending could lose keyboard focus. Notification counts could be stale. | Open notifications, search for a task, submit a chat question, close with Escape. Test cancellation, failed loads and retry states. |

Chromium checks covered 18 route entries and 19 additional views in light and dark at 320 and 1440 CSS pixels. Automated axe checks used WCAG 2 A/AA and 2.1 AA tags. The gallery omits duplicate board entry points. Separate checks included short viewports and keyboard navigation. Automated checks do not certify accessibility.

The local backend health and login page were checked separately. The main walkthrough used fixtures. Live sign-in, email tokens, OAuth, Turnstile, GitHub webhooks, LLM calls, cross-client synchronization, file upload and destructive account changes were outside this walkthrough. No production credentials are needed for the preview.
