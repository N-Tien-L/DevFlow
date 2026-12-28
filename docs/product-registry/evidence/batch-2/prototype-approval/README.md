# Workspace settings and audit in Product Prototype

The owner approved the polished Gallery designs and their application to Prototype. Both use the shared Gallery components and read the live mock workspace session. Prototype routes are `#product/settings/general` and `#product/settings/audit`, with Mobile and Studio variants.

[Before](before.log) reproduced the missing Settings links. [Integrated check](integrated.log) covers 1440 × 900 and 390 × 844. It verifies rename, default-board routing, draft protection through the picker and Settings link, shared settings-to-audit events, AUTH and BOARD filters, date and actor filters, full CSV/JSON export, error scenarios, role refresh, workspace isolation, erasure retry, and old links after erasure. Browser Back with an unsaved draft was outside the tested controls.

The audit and deletion are fixture operations. Approval covers Prototype. Production adapters and migration readiness remain separate.

The existing Gallery acceptance, product journeys, onboarding, identity, settings and adapter regression outputs are in this folder. Intermediate runs document test locator and popover transition adjustments separately from the final integrated check.
