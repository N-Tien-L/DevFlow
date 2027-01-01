# Owner approvals and instructions (evidence log)

This file records owner instructions that are used as **approval evidence** in the Registry. It does not implement or approve product changes beyond the stated scope.

## 2026-12-22 — Unified DevFlow UI workflow (owner instruction for Registry correction)

Recorded verbatim in intent from the owner brief for this Registry correction session:

- **Component Gallery** is the design and review workspace for UI/UX units (tokens, primitives, composites, business components, modals/drawers, layouts, alternatives, responsive behavior, states, accessibility). It may contain multiple design variants A/B/C and is **not** required to cover 100% of business interaction, full navigation, or backend integration. Missing business interaction in Gallery is **not** a product gap.
- **Product Prototype** at `#product/dashboard` is the single official integrated preview surface for the owner to evaluate the full DevFlow experience. Component Gallery and Product Prototype share one preview app and infrastructure and may share components; they are not independent products that must reach feature parity with each other.
- Prototype target: full functional parity with current UI-scope business behaviour, preserving production frontend capabilities, screens/entry points/navigation, user journeys, business rules, permissions, validation, API/DTO contracts, state transitions, mock realtime semantics, error handling and recovery, with low rewrite cost for migration. Prototype may use fixtures/local state/mock adapters to reach **mock business parity**; it is not required to connect to a real backend.
- Approved UI is applied to Prototype. Production frontend and backend on `origin/develop` remain the functional baseline. Migration readiness is assessed separately from implementation. Prototype is **not** asserted to already have 100% parity.
- Historical references (`docs/wireframes/`, `docs/design-review/`, `frontend/demo/`, old alternatives and audit reports) are reference sources, not parallel products.

**Scope limitation:** this instruction approves the workflow, stage roles and evaluation model. It does **not** approve every existing route, screen detail, visual token deviation or behaviour, and it does not override DEC-017/DEC-018/DEC-023 drift items (which still need owner confirmation).

## 2026-12-22 — Chốt tạm đợt 1.5

Owner đã review xong và đồng ý giữ protocol hiện tại để chuyển sang đợt tiếp theo. Dời polish sang vòng sau. Dùng [bản đã kiểm tra lại](VERIFICATION_REPORT.md) làm mốc hồi quy. Giữ nguyên các giới hạn đã ghi, trạng thái từng GAP và quyết định thiết kế còn mở. Mốc này không xác nhận đủ parity hay sẵn sàng migration.

[Kế hoạch và prompt đợt 2](BATCH_2_PROMPT.md) là đề xuất triển khai tiếp theo.

## 2026-12-22 — Cài đặt workspace và nhật ký

Owner duyệt hai màn Gallery sau khi xem [bố cục đã chỉnh](evidence/batch-2/ui-polish/results.json) và yêu cầu đưa cả hai vào Product Prototype. Phê duyệt bao gồm giao diện cài đặt chung và nhật ký đã trình bày, cùng việc dùng giao diện đó trong Prototype. Xác nhận này chỉ áp dụng cho môi trường xem thử bằng dữ liệu mẫu.

## 2026-12-22 — Chốt đợt 2

Owner xác nhận chốt đợt 2 trong Product Prototype. GAP-011 đến GAP-016 đều đạt trong phạm vi dữ liệu mẫu. Mốc bàn giao gồm [kiểm chứng đợt 2](evidence/batch-2/REVIEW.md) và [kiểm tra tích hợp hai màn đã duyệt](evidence/batch-2/prototype-approval/README.md). Việc tích hợp production và đánh giá migration thuộc phạm vi riêng.

## Batch 3 — Tích hợp theo giao diện Product Prototype hiện tại

Owner yêu cầu thực hiện cả sáu nhóm sau khi đối chiếu trực tiếp với Prototype. Phạm vi tích hợp là hành vi mẫu vào Dashboard C, Kanban và Backlog đang dùng. Các điểm vào và điều khiển bổ sung nằm trong shell Product. Gallery Batch 3 được giữ làm bản thử độc lập có liên kết tới Prototype hiện tại. Xem [kết quả tích hợp](evidence/batch-3/PROTOTYPE.md).

## Chốt Batch 3 trong Product Prototype

Owner yêu cầu chốt nếu không còn blocker. Các gate cho luồng mock đã qua và Batch 3 được chốt trong phạm vi đó. GAP-013 đã kiểm tra lại. Năm nhóm GAP-017, GAP-019, GAP-020, GAP-021 và GAP-022 đạt. GAP-018 đã có snapshot hiện tại và lịch sử theo board, giữ PARTIALLY_RESOLVED đối với công thức tiến độ quá khứ. GAP-051 tiếp tục DEFERRED. Phạm vi chốt không bao gồm production parity hoặc migration.

[Mốc kiểm chứng tích hợp](evidence/batch-3/PROTOTYPE.md) · [Kiểm tra sau chỉnh dialog](evidence/batch-3/polish.cfbkeD/REVIEW.md) · [Smoke test Orca](evidence/batch-3/orca-live.32FiK0/final-progress.log)

## Chốt đợt 4 trong Product Prototype

Owner xác nhận đã chốt đợt 4. Giữ phạm vi dữ liệu mẫu của [báo cáo triển khai](evidence/batch-4/REVIEW.md). [Review sau nghiệm thu](evidence/batch-4/FOLLOW_UP.md) ghi các sai lệch cần xử lý tiếp. Mốc này không xác nhận migration hay phê duyệt thay đổi giới hạn task ở DEC-023.

## Chốt thiết kế Task Detail tối giản (sau Đợt 5)

Owner chốt bố cục Task Detail chỉ đọc (Header + badge/chip màu nhãn + meta gọn + Mô tả + 1 luồng Thảo luận + Git & CI), toàn bộ form sửa gom vào 1 nút `Cấu hình` mở modal riêng (Thuộc tính, Nhãn, Phụ thuộc, Trường tùy chỉnh, Lưu trữ, QA tools). Đồng thời yêu cầu triển khai **Multiple Assignees** trên Prototype theo contract dùng chung với production ([MULTI_ASSIGNEE_PROD_PROMPT.md](MULTI_ASSIGNEE_PROD_PROMPT.md)).

## 2026-12-23 — PR-0 shared frontend foundations

Owner instruction: “Duyệt DEC-013 và DEC-018. Chốt Prototype, xác minh Registry và chuẩn bị OpenSpec cho PR-0.”

- DEC-013 approves reuse of production UiPrimitives and the existing stack, with scoped shadcn/Radix wrappers as needed. Kibo remains a reference. No blanket dependency adoption.
- DEC-018 approves Light/Dark success, warning, destructive and chart tokens from the Gallery. See [the source comparison](evidence/pr-0/REVIEW.md).

Scope covers design direction and migration strategy. Screen approvals, production parity, implementation and release remain separate decisions.

## 2026-12-23 — Owner decisions for PR-2 / PR-3 / PR-5 (DEC-022, DEC-023, DEC-015, DEC-016)

Owner confirmed the remaining open migration decisions to unblock PR-2, PR-3 and PR-5 without further pauses:

- **DEC-022:** Keep `@dnd-kit/react` on production frontend (do not replace with Gallery `@dnd-kit/core`).
- **DEC-023:** Keep production validation limits of `255` characters for task titles and `5000` characters for comments (`GAP-060` no longer blocks production migration; prototype alignment remains separate).
- **DEC-015:** Keep `GAP-041` (separate CI failure ownership claim/help/handoff) `DEFERRED`.
- **DEC-016:** Keep production `ChatPanel` for Q&A/breakdown (do not treat triage AI as chat).

Scope covers these architectural/contract decisions only. Per-PR implementation verification, security review and release gates remain separate.

## 2026-12-31: CI and AI flow (DEC-027)

The owner approved the mockup of four screens (task detail with tabs, assistant beside the task, saving a fix, CI failures page) and asked for the proposal and the implementation. DEC-027 supersedes DEC-006 and extends DEC-016. The scope is the design direction of [ci-ai-flow-redesign](../../openspec/changes/archive/2026-12-31-ci-ai-flow-redesign/proposal.md). Release and the update of the Gallery and the Prototype remain separate.

## 2027-01-01: Ask the project (DEC-028)

The owner approved the wireframe of the panel with nine scenes and the design of four AI feature groups. DEC-028 extends DEC-016. The scope is the design direction of [ai-project-ask](../../openspec/changes/ai-project-ask/proposal.md). Release and the update of the Gallery and the Prototype remain separate.

## 2027-01-01: Help in a task (DEC-029)

The owner saw screenshots of the running demo, asked for changes and approved the changed screens. DEC-029 extends DEC-028. The scope is the panel opened from a task of [ai-task-help](../../openspec/changes/ai-task-help/proposal.md). Release and the update of the Gallery and the Prototype remain separate.

## 2027-01-01: Plan work with AI (DEC-030)

The owner saw screenshots of the running demo, asked for changes and approved the changed screens. DEC-030 extends DEC-028. The scope is the plan review and the board draft of [ai-planning](../../openspec/changes/ai-planning/proposal.md). Release and the update of the Gallery and the Prototype remain separate.
