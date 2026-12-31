# Changelog

Versions follow [Semantic Versioning](https://semver.org/). Pull requests into `main` are releases.

## Unreleased

- Project chat can use sprint information, the user's time zone and previous turns.
- The [five-service QA setup](scripts/qa/README.md) checks the local stack before the P0 smoke scenarios.

- **CI failures are analysed automatically** when the run belongs to a task. The result is stored and shared, runs of one
  failure group reuse it, and owners and admins set a daily limit or turn it off. Off by default
  (`DEVFLOW_AI_AUTO_ANALYSIS_ENABLED`, on with `DEVFLOW_CI_MEMORY=true` on the demo stack).
- **The team's own fix comes first.** Saving it needs no approval, and it is marked when CI passed afterwards.
- **Task details have tabs:** AI, Comments with files, Git and CI, Activity. The assistant opens with the task as context.
- **The CI failures page** replaces the AI analysis page, and people get one notification per failure, after the analysis.

## 1.0.0

The first release. `main` held only the project scaffold before.

### Product

- **Accounts:** registration with email confirmation and bot protection, sign-in with GitHub, two-factor sign-in, password
  recovery, personal access tokens, account deletion.
- **Workspaces:** members, roles and invitations, audit log with export, settings, search across the workspace, deletion.
- **Boards:** Kanban with drag and drop, list, timeline, calendar, backlog, sprints and reports; labels, custom fields,
  filters, checklists, dependencies, attachments, comments with mentions, automation rules, recurring tasks, templates,
  export. Changes and presence appear live.
- **Git and CI:** signed GitHub webhooks, commits and pull requests linked to tasks, failed CI runs with a cleaned log and
  groups of similar failures.
- **AI:** summary of a failed run, suggested fix, checklist, task breakdown, board draft, chat about the project,
  deadline risk. An analysis of a failed run starts only when somebody asks for it. MCP server for coding agents.
- **Memory of solved CI failures:** a member writes down the fix, an owner or admin approves it, and it appears at similar
  failures. Off by default (`DEVFLOW_CI_MEMORY=true` on the demo stack).
- **Notifications:** inbox, email, digests, Slack and Discord, mute per board or task.
- **Interface:** the approved prototype on all pages, Vietnamese and English, light and dark, from 390 px.

### Architecture

- Five services (Auth, Board, GitCI, AI, Notification) behind one gateway, a database each, RabbitMQ between them.
- The modular monolith in `backend/app` stays for comparison.
- Backup, restore, replay of quarantined events, metrics and dashboards, instructions for hosting behind Cloudflare
  ([docs/DEPLOY_SPLIT.md](docs/DEPLOY_SPLIT.md)).

### Known limits

- [docs/SPLIT_STACK_LIMITATIONS.md](docs/SPLIT_STACK_LIMITATIONS.md) lists what needs an outside account and what differs
  from the monolith.
- Not tested yet: a hosted environment, a physical phone, a screen reader, load on a hosted machine.
