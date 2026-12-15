# Direction C local preview

From the frontend directory, run `npm ci`, `npm run build`, then `npm run demo`. Open [the board](http://127.0.0.1:4179/boards/b-1). Set DEMO_PORT to choose a different port. Run `node --test demo/check.mjs` to verify the sample data.

The preview serves the built React app on loopback. It supplies a synthetic session on workspace pages and uses a separate, in-memory API. Open /login directly to see the signed-out layout. The demo is shared between local tabs and restarts reset the data. Never enter real credentials or sensitive information.

Try searching for VNPay, opening T-001 and its pull request, creating a task from a template, moving it, updating a checklist, marking notifications read, editing a rule, or asking the assistant about progress. Reports and Git activity use example data. WebSocket responses and chat suggestions are simulated. There is no live synchronization, email delivery, GitHub authorization, secret rotation, file storage or account administration. Unimplemented API actions return an explicit error. Use a configured backend to test those operations.

The app does not import this server. Do not deploy this preview or expose it through a public proxy.
