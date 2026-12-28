# Owner decisions, 2026-12-28

Given by the product owner in the working session after reviewing screenshots and the list of extra prototype features.

1. **Auth illustration:** option A. Below the two-column width, login and register show a 112px illustration strip on top of the card. The desktop layout does not change.
2. **Keep, hidden until a backend exists:** overview dashboard, review queue, CI failure ownership, notification search.
3. **Removed from the prototype:** marking a notification unread again, and nested comment replies.

The list shown to the owner also had label and assignee filters on My Tasks. The prototype never showed them there, so nothing changed.

Kept features are visible in the review build and absent when the prototype is built with `VITE_DEMO_CONTROLS=false`. `VITE_FUTURE_FEATURES` overrides this.
