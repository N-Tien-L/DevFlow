<!-- GENERATED FILE — do not edit tables by hand. Source: docs/product-registry/data/ui-assets.json + decisions.json. Run: node docs/product-registry/scripts/generate.mjs -->
# UI Asset Registry

| ID | Asset | Source | Gallery | Prototype usage | Reuse | Related design | Scope |
|---|---|---|---|---|---|---|---|
| UI-LAYOUT-001 | Workspace dashboard | docs/component-gallery/src/sections/DashboardViews.tsx#DashboardViews | #dashboard | SHARED | SHARED | DEC-004 APPROVED (COMPONENT_DESIGN) | Review variants and prototype local aggregation have different scope. |
| UI-BOARD-001 | Kanban board | docs/component-gallery/src/Board.tsx#Board | #board | SHARED | SHARED | DEC-005 APPROVED (COMPONENT_DESIGN) | Shared sample board. FirstBoard has its own fixture and behavior. |
| UI-BOARD-002 | Task detail | docs/component-gallery/src/sections/TaskDetail.tsx#TaskDetail | #detail | SHARED | SHARED | DEC-006 SUPERSEDED (COMPONENT_DESIGN) | Title and comment limits drift from production. See DEC-023. |
| UI-BOARD-003 | Backlog table | docs/component-gallery/src/sections/TableSection.tsx#TableDemo | #backlog | SHARED | SHARED | DEC-007 APPROVED (COMPONENT_DESIGN) |  |
| UI-BOARD-004 | Month calendar | docs/component-gallery/src/sections/KiboCalendar.tsx#CalendarDemo | #calendar | SHARED | SHARED | DEC-008 APPROVED (COMPONENT_DESIGN) |  |
| UI-BOARD-005 | Roadmap | docs/component-gallery/src/sections/KiboSection.tsx#RoadmapDemo | #calendar, #board | NOT_APPLIED | REUSABLE |  | The product calendar does not mount the Gallery roadmap. |
| UI-BOARD-006 | Sprint review timeline | docs/component-gallery/src/sections/SprintReview.tsx#SprintReview | #sprint | SHARED | SHARED | DEC-008 APPROVED (COMPONENT_DESIGN) |  |
| UI-BOARD-007 | Kibo Kanban BoardDemo | docs/component-gallery/src/components/kibo-ui/kanban/index.tsx#BoardDemo | #compare/board | SHARED | SHARED | DEC-022 APPROVED (DESIGN_DIRECTION) | The comparison shell and alternate B are Gallery-only. Production DnD integration remains undecided. |
| UI-CI-001 | CI triage | docs/component-gallery/src/sections/Triage.tsx#Triage | #triage | SHARED | SHARED | DEC-009 APPROVED (COMPONENT_DESIGN) | Fixture review behavior, separate from project chat. |
| UI-NOTIF-001 | Notification inbox | docs/component-gallery/src/sections/Inbox.tsx#Inbox | #notifications | SHARED | SHARED | DEC-010 APPROVED (COMPONENT_DESIGN) |  |
| UI-WORK-001 | Workspace settings | docs/component-gallery/src/sections/WorkspaceSettings.tsx#WorkspaceSettings | #settings | SHARED | SHARED | DEC-011 APPROVED (COMPONENT_DESIGN) |  |
| UI-AI-001 | AI Elements showcase | docs/component-gallery/src/sections/AiSection.tsx#AiSection | #ai | NOT_APPLIED | REUSABLE |  | Primitive showcase with no ChatPanel or real chat transport. |
| UI-LIB-001 | shadcn/ui showcase | docs/component-gallery/src/sections/ShadcnSection.tsx#ShadcnSection | #shadcn | UNKNOWN | NEEDS_ASSESSMENT |  | Showcase for primitives and overlay states. Individual imports may be shared. |
| UI-LIB-002 | Feedback showcase | docs/component-gallery/src/sections/FeedbackSection.tsx#FeedbackSection | #feedback | UNKNOWN | NEEDS_ASSESSMENT |  | Visual and local feedback scenarios. |
| UI-LIB-003 | Mantine showcase | docs/component-gallery/src/sections/MantineSection.tsx#MantineSection | #mantine | UNKNOWN | NEEDS_ASSESSMENT |  | Library comparison. |
| UI-LIB-004 | Kibo showcase | docs/component-gallery/src/sections/KiboSection.tsx#KiboSection | #kibo | UNKNOWN | NEEDS_ASSESSMENT |  |  |
| UI-LIB-005 | TanStack table showcase | docs/component-gallery/src/sections/TableSection.tsx#TableSection | #table, #compare/table | UNKNOWN | NEEDS_ASSESSMENT |  |  |
| UI-LIB-006 | Gallery design tokens | docs/component-gallery/src/index.css#CSS custom properties | #overview | SHARED | SHARED | DEC-012 APPROVED (DESIGN_DIRECTION), DEC-018 APPROVED (DESIGN_DIRECTION) | Direction approval covers visual identity. Semantic tokens remain open. |
| UI-TEAM-001 | Team review | docs/component-gallery/src/sections/TeamReview.tsx#TeamReview | #team | NOT_APPLIED | REUSABLE |  |  |
| UI-BOARD-008 | Newly created board | docs/component-gallery/src/product/identity/FirstBoard.tsx#FirstBoard |  | PROTOTYPE_ONLY | NEEDS_ASSESSMENT |  | New board variant adds its own local task behavior. |
| UI-PRIMITIVE-001 | Button | docs/component-gallery/src/components/ui/button.tsx#Button | #shadcn | SHARED | SHARED | DEC-013 APPROVED (DESIGN_DIRECTION) | Direct source reuse in a verified import path. |
| UI-PRIMITIVE-002 | Badge | docs/component-gallery/src/components/ui/badge.tsx#Badge | #shadcn | SHARED | SHARED | DEC-013 APPROVED (DESIGN_DIRECTION) | Direct source reuse in a verified import path. |
| UI-PRIMITIVE-003 | Dialog | docs/component-gallery/src/components/ui/dialog.tsx#Dialog | #shadcn | SHARED | SHARED | DEC-013 APPROVED (DESIGN_DIRECTION) | Direct source reuse in a verified import path. |
| UI-PRIMITIVE-004 | Sheet | docs/component-gallery/src/components/ui/sheet.tsx#Sheet | #shadcn | SHARED | SHARED | DEC-013 APPROVED (DESIGN_DIRECTION) | Direct source reuse in a verified import path. |
| UI-PRIMITIVE-005 | Skeleton | docs/component-gallery/src/components/ui/skeleton.tsx#Skeleton | #shadcn | UNKNOWN | NEEDS_ASSESSMENT | DEC-013 APPROVED (DESIGN_DIRECTION) | Usage and mapping across product states require targeted review. |
| UI-PRIMITIVE-006 | Empty state | docs/component-gallery/src/components/ui/empty.tsx#Empty | #shadcn | UNKNOWN | NEEDS_ASSESSMENT | DEC-013 APPROVED (DESIGN_DIRECTION) | Usage and mapping across product states require targeted review. |
| UI-WORK-002 | Workspace general settings and erasure | docs/component-gallery/src/product/workspace/ReviewSettings.tsx#General | #settings/general | SHARED | REUSABLE | DEC-024 APPROVED (COMPONENT_DESIGN) | Local session fixture. Prototype component design approved. |
| UI-WORK-003 | Workspace audit log and export | docs/component-gallery/src/product/workspace/ReviewSettings.tsx#Audit | #settings/audit | SHARED | REUSABLE | DEC-024 APPROVED (COMPONENT_DESIGN) | Local session fixture. Prototype component design approved. |
| UI-SHOWCASE-001 | My Tasks and board workflow review | docs/component-gallery/src/product/board-review/Review.tsx#Review | #batch-3, #batch-3/:boardId, #batch-3/:boardId/:taskId | NOT_APPLIED | NEEDS_ASSESSMENT | DEC-025 APPROVED (WORKFLOW) | Standalone study. The existing Product components share scoped behavior and controls with the study. |
