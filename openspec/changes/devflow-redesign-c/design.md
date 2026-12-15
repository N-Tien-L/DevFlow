## Context
Direction C combines the sidebar from A and the list/detail layout and branding from B. Refer to docs/design-review/?v=c and the route inventory in coverage.md.

## Goals / Non-Goals
Cover all existing screens including loading, errors, mobile and dialogs. No server, routing, authorization, DTO, events, database or storage changes except local appearance preference.

## Decisions
Use Tailwind 4 themes and shared primitives. Manrope is locally hosted. Remap slate and indigo utilities to warm neutral and terracotta scales, bg-white to surface in dark mode. Shared variables --df-canvas, --df-surface, --df-surface-subtle, --df-border, --df-ink, --df-ink-secondary, --df-ink-muted, --df-brand, --df-brand-hover. Use dark: classes and inherited tokens. App wraps authenticated routes in a responsive sidebar and leaves public and invitation flows independent. Keep board selectors and board-specific actions reachable. Detailed editing stays in the current modal. Show a read-only preview alongside the list on desktop. Preserve filters, realtime, focus and permissions.

## Risks / Trade-offs
Compact controls may hide active filters. Provide visible status and accessible disclosure. Test narrow widths, overlays and keyboard use. Revert frontend changes together if needed.
