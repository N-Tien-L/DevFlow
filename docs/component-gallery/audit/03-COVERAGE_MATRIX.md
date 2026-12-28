# 03 · Coverage matrix

> **Ảnh chụp trước đợt 1.** Tra [quyết định hiện tại theo GAP](12-DUPLICATION_REVIEW.md) và [registry](../PROTOTYPE_REGISTRY.md) trước khi giao việc. Các trạng thái và checkbox bên dưới được giữ để đối chiếu lịch sử.

Mỗi mã C là một hành vi hoặc một nhóm thao tác cùng mục tiêu, không phải endpoint hay component. Thí dụ CRUD label là một nhóm, transfer ownership tách riêng vì khác actor và hậu quả. Đối chiếu theo cùng mã với [PRODUCTION CAPABILITY INVENTORY](02-PRODUCTION_CAPABILITY_INVENTORY.md). Chỉ nhánh #product được tính là trải nghiệm tích hợp. Trang so sánh hoặc wireframe rời không thay thế entry point.

- Visual đánh giá có đủ bề mặt để mô tả thao tác ở trạng thái chính. COMPLETE ở đây chỉ nói tới biểu diễn. Interaction đòi bằng chứng thao tác trình duyệt, PARTIAL có thử một phần hoặc thử thành phần cùng nguồn ở gallery. Nếu có UI nhưng chưa thử đường đi cần thiết, để NOT_VERIFIED.
- Functional đòi đúng kết quả trong ranh giới hành vi được ghi, kể cả điều kiện quyền áp dụng. COMPLETE hẹp chỉ xác nhận hành vi cục bộ trong fixture, không nói API đã nối hoặc toàn flow đạt. Một GAP có thể chứa cả hành vi cần giữ và thiếu sót cùng luồng. MISSING theo source khi không có control, không gán PASS cho code tĩnh. INCONSISTENT khi có hành vi trái chuẩn.
- Bộ web 153 nhóm. Ngoài bộ này có 9 PROTOTYPE_ONLY, 4 NOT_APPLICABLE với parity SPA và 1 NOT_VERIFIED của split demo. Mọi mục đều giữ trong bảng. Không suy rộng thành % hoàn thành sản phẩm.

| Module | N | Đủ | Một phần | Thiếu | Sai | Chưa rõ | P0 | P1 | P2 | P3 |
|---|---|---|---|---|---|---|---|---|---|---|
| Identity | 21 | 0 | 0 | 21 | 0 | 0 | 4 | 4 | 0 | 1 |
| Workspace | 17 | 0 | 6 | 10 | 1 | 0 | 3 | 3 | 0 | 0 |
| Shell | 13 | 4 | 4 | 2 | 2 | 1 | 0 | 3 | 2 | 0 |
| Productivity | 4 | 0 | 3 | 1 | 0 | 0 | 1 | 2 | 1 | 0 |
| Board | 33 | 0 | 5 | 28 | 0 | 0 | 2 | 8 | 0 | 0 |
| Task | 33 | 4 | 7 | 21 | 1 | 0 | 2 | 7 | 0 | 0 |
| GitCI | 9 | 0 | 5 | 4 | 0 | 0 | 2 | 3 | 0 | 0 |
| AI | 11 | 1 | 3 | 7 | 0 | 0 | 1 | 3 | 0 | 0 |
| Notifications | 12 | 2 | 7 | 3 | 0 | 0 | 0 | 4 | 0 | 1 |
| Tổng | 153 | 11 | 40 | 97 | 4 | 1 | 15 | 37 | 3 | 2 |

| Trục web | COMPLETE | PARTIAL | MISSING | INCONSISTENT | NOT_VERIFIED |
|---|---|---|---|---|---|
| Visual | 20 | 35 | 97 | 0 | 1 |
| Interaction | 11 | 32 | 97 | 4 | 9 |
| Functional | 11 | 40 | 97 | 4 | 1 |

| ID | Hành vi | Bằng chứng gallery | Visual | Interaction | Functional | Nhóm |
|---|---|---|---|---|---|---|
| C001 | Login mật khẩu + Turnstile | routes.ts | MISSING | MISSING | MISSING | [GAP-001](04-GAP_REGISTER.md#gap-001) |
| C002 | Register + checklist mật khẩu + chống enumeration | routes.ts | MISSING | MISSING | MISSING | [GAP-001](04-GAP_REGISTER.md#gap-001) |
| C003 | Khám phá provider và authorize | routes.ts | MISSING | MISSING | MISSING | [GAP-002](04-GAP_REGISTER.md#gap-002) |
| C004 | Callback và exchange handoff | routes.ts | MISSING | MISSING | MISSING | [GAP-002](04-GAP_REGISTER.md#gap-002) |
| C005 | Challenge TOTP | routes.ts | MISSING | MISSING | MISSING | [GAP-003](04-GAP_REGISTER.md#gap-003) |
| C006 | Recovery code một lần | routes.ts | MISSING | MISSING | MISSING | [GAP-003](04-GAP_REGISTER.md#gap-003) |
| C007 | Bootstrap me và refresh xoay vòng | product/index.tsx routes.ts | MISSING | MISSING | MISSING | [GAP-004](04-GAP_REGISTER.md#gap-004) |
| C008 | Expired và returnTo an toàn | product/index.tsx routes.ts | MISSING | MISSING | MISSING | [GAP-004](04-GAP_REGISTER.md#gap-004) |
| C009 | Sign out và xóa phiên | product/index.tsx routes.ts | MISSING | MISSING | MISSING | [GAP-004](04-GAP_REGISTER.md#gap-004) |
| C010 | Verify email | routes.ts | MISSING | MISSING | MISSING | [GAP-005](04-GAP_REGISTER.md#gap-005) |
| C011 | Resend verification | routes.ts | MISSING | MISSING | MISSING | [GAP-005](04-GAP_REGISTER.md#gap-005) |
| C012 | Forgot password | routes.ts | MISSING | MISSING | MISSING | [GAP-005](04-GAP_REGISTER.md#gap-005) |
| C013 | Reset password | routes.ts | MISSING | MISSING | MISSING | [GAP-005](04-GAP_REGISTER.md#gap-005) |
| C014 | Xem profile | WorkspaceSettings.tsx | MISSING | MISSING | MISSING | [GAP-006](04-GAP_REGISTER.md#gap-006) |
| C015 | Link và unlink GitHub | WorkspaceSettings.tsx | MISSING | MISSING | MISSING | [GAP-006](04-GAP_REGISTER.md#gap-006) |
| C016 | Xác nhận xóa tài khoản | WorkspaceSettings.tsx | MISSING | MISSING | MISSING | [GAP-006](04-GAP_REGISTER.md#gap-006) |
| C017 | Bật TOTP có xác minh | WorkspaceSettings.tsx | MISSING | MISSING | MISSING | [GAP-007](04-GAP_REGISTER.md#gap-007) |
| C018 | Xem và thay mã dự phòng | WorkspaceSettings.tsx | MISSING | MISSING | MISSING | [GAP-007](04-GAP_REGISTER.md#gap-007) |
| C019 | Xem phiên và revoke từng phiên | WorkspaceSettings.tsx | MISSING | MISSING | MISSING | [GAP-007](04-GAP_REGISTER.md#gap-007) |
| C020 | Liệt kê và tạo PAT | Triage.tsx | MISSING | MISSING | MISSING | [GAP-008](04-GAP_REGISTER.md#gap-008) |
| C021 | Copy snippet một lần và revoke | Triage.tsx | MISSING | MISSING | MISSING | [GAP-008](04-GAP_REGISTER.md#gap-008) |
| C022 | Chọn và tìm workspace | product/index.tsx contract.ts | PARTIAL | PARTIAL | PARTIAL | [GAP-009](04-GAP_REGISTER.md#gap-009) |
| C023 | Tạo workspace | product/index.tsx contract.ts | MISSING | MISSING | MISSING | [GAP-009](04-GAP_REGISTER.md#gap-009) |
| C024 | Chọn board theo workspace | product/index.tsx contract.ts | PARTIAL | PARTIAL | PARTIAL | [GAP-009](04-GAP_REGISTER.md#gap-009) |
| C025 | Tạo board và khởi tạo cột | product/index.tsx contract.ts | MISSING | MISSING | MISSING | [GAP-009](04-GAP_REGISTER.md#gap-009) |
| C026 | Preview lời mời qua API mobile | routes.ts | NOT_APPLICABLE | NOT_APPLICABLE | NOT_APPLICABLE | [GAP-010](04-GAP_REGISTER.md#gap-010) |
| C027 | Accept sau xác thực | routes.ts | MISSING | MISSING | MISSING | [GAP-010](04-GAP_REGISTER.md#gap-010) |
| C028 | Tách quyền xem tích hợp | WorkspaceSettings.tsx Demo.tsx · probe | PARTIAL | INCONSISTENT | INCONSISTENT | [GAP-011](04-GAP_REGISTER.md#gap-011) |
| C029 | Ngữ cảnh ADMIN trung gian | WorkspaceSettings.tsx Demo.tsx · probe | MISSING | MISSING | MISSING | [GAP-011](04-GAP_REGISTER.md#gap-011) |
| C030 | Roster và tìm kiếm | WorkspaceSettings.tsx Members | PARTIAL | NOT_VERIFIED | PARTIAL | [GAP-012](04-GAP_REGISTER.md#gap-012) |
| C031 | Mời theo email và role | WorkspaceSettings.tsx Members | PARTIAL | PARTIAL | PARTIAL | [GAP-012](04-GAP_REGISTER.md#gap-012) |
| C032 | Xem và revoke lời mời | WorkspaceSettings.tsx Members | PARTIAL | PARTIAL | PARTIAL | [GAP-012](04-GAP_REGISTER.md#gap-012) |
| C033 | Promote và demote | WorkspaceSettings.tsx Members | PARTIAL | PARTIAL | PARTIAL | [GAP-012](04-GAP_REGISTER.md#gap-012) |
| C034 | Remove | WorkspaceSettings.tsx Members | MISSING | MISSING | MISSING | [GAP-012](04-GAP_REGISTER.md#gap-012) |
| C035 | Transfer ownership | WorkspaceSettings.tsx Members | MISSING | MISSING | MISSING | [GAP-012](04-GAP_REGISTER.md#gap-012) |
| C036 | Đổi tên và board mặc định | WorkspaceSettings.tsx scopes | MISSING | MISSING | MISSING | [GAP-013](04-GAP_REGISTER.md#gap-013) |
| C037 | Xóa workspace chỉ O | WorkspaceSettings.tsx scopes | MISSING | MISSING | MISSING | [GAP-013](04-GAP_REGISTER.md#gap-013) |
| C038 | Lọc và xem audit | routes.ts | MISSING | MISSING | MISSING | [GAP-014](04-GAP_REGISTER.md#gap-014) |
| C039 | Export audit CSV/JSON | routes.ts | MISSING | MISSING | MISSING | [GAP-014](04-GAP_REGISTER.md#gap-014) |
| C040 | Search workspace | product/routes.ts product/index.tsx shell · deep-links | PARTIAL | PARTIAL | PARTIAL | [GAP-015](04-GAP_REGISTER.md#gap-015) |
| C041 | Deep link từ ngoài | product/routes.ts product/index.tsx shell · deep-links | PARTIAL | PARTIAL | PARTIAL | [GAP-015](04-GAP_REGISTER.md#gap-015) |
| C042 | Mở detail rồi Back/Forward giữ ngữ cảnh | product/routes.ts product/index.tsx shell · deep-links | COMPLETE | COMPLETE | COMPLETE | [GAP-015](04-GAP_REGISTER.md#gap-015) |
| C043 | Mở và đóng drawer di động | product/routes.ts product/index.tsx shell · deep-links | COMPLETE | COMPLETE | COMPLETE | [GAP-015](04-GAP_REGISTER.md#gap-015) |
| C044 | Focus bộ lọc và chống IME | Board.tsx product/index.tsx · keyboard | COMPLETE | COMPLETE | COMPLETE | [GAP-016](04-GAP_REGISTER.md#gap-016) |
| C045 | 1–4 đổi view | Board.tsx product/index.tsx · keyboard | PARTIAL | INCONSISTENT | INCONSISTENT | [GAP-016](04-GAP_REGISTER.md#gap-016) |
| C046 | Trợ giúp và phím tạo | Board.tsx product/index.tsx · keyboard | PARTIAL | PARTIAL | PARTIAL | [GAP-016](04-GAP_REGISTER.md#gap-016) |
| C047 | VI/EN và lưu lựa chọn | Board.tsx product/index.tsx · keyboard | COMPLETE | INCONSISTENT | INCONSISTENT | [GAP-016](04-GAP_REGISTER.md#gap-016) |
| C048 | Theme và lưu lựa chọn | Board.tsx product/index.tsx · keyboard | COMPLETE | COMPLETE | COMPLETE | [GAP-016](04-GAP_REGISTER.md#gap-016) |
| C049 | Việc của tôi | DashboardViews.tsx · L65–79 | PARTIAL | PARTIAL | PARTIAL | [GAP-017](04-GAP_REGISTER.md#gap-017) |
| C050 | Lọc, sắp xếp và phân trang liên board | DashboardViews.tsx · L65–79 | MISSING | MISSING | MISSING | [GAP-017](04-GAP_REGISTER.md#gap-017) |
| C051 | Progress và chuỗi ngày | DashboardViews.tsx DashboardChart.tsx | PARTIAL | NOT_VERIFIED | PARTIAL | [GAP-018](04-GAP_REGISTER.md#gap-018) |
| C052 | Feed phân trang | DashboardViews.tsx DashboardChart.tsx | PARTIAL | NOT_VERIFIED | PARTIAL | [GAP-018](04-GAP_REGISTER.md#gap-018) |
| C053 | Sửa tên/mô tả board | Board.tsx gallery.tsx | MISSING | MISSING | MISSING | [GAP-019](04-GAP_REGISTER.md#gap-019) |
| C054 | CRUD cột và status category | Board.tsx gallery.tsx | MISSING | MISSING | MISSING | [GAP-019](04-GAP_REGISTER.md#gap-019) |
| C055 | Reorder cột | Board.tsx gallery.tsx | MISSING | MISSING | MISSING | [GAP-019](04-GAP_REGISTER.md#gap-019) |
| C056 | WIP mềm | Board.tsx gallery.tsx | MISSING | MISSING | MISSING | [GAP-019](04-GAP_REGISTER.md#gap-019) |
| C057 | Archive/restore board | Board.tsx | MISSING | MISSING | MISSING | [GAP-020](04-GAP_REGISTER.md#gap-020) |
| C058 | Delete board có xác nhận | Board.tsx | MISSING | MISSING | MISSING | [GAP-020](04-GAP_REGISTER.md#gap-020) |
| C059 | Bộ lọc chung | Board.tsx TableSection.tsx | PARTIAL | PARTIAL | PARTIAL | [GAP-021](04-GAP_REGISTER.md#gap-021) |
| C060 | Sắp xếp List | Board.tsx TableSection.tsx | COMPLETE | PARTIAL | PARTIAL | [GAP-021](04-GAP_REGISTER.md#gap-021) |
| C061 | Preset lưu, áp dụng, xóa | Board.tsx TableSection.tsx | MISSING | MISSING | MISSING | [GAP-021](04-GAP_REGISTER.md#gap-021) |
| C062 | Preview hàng | TableSection.tsx · extra | MISSING | MISSING | MISSING | [GAP-022](04-GAP_REGISTER.md#gap-022) |
| C063 | Chọn nhiều | TableSection.tsx · extra | COMPLETE | NOT_VERIFIED | PARTIAL | [GAP-022](04-GAP_REGISTER.md#gap-022) |
| C064 | Bulk move/assign/priority/archive | TableSection.tsx · extra | MISSING | MISSING | MISSING | [GAP-022](04-GAP_REGISTER.md#gap-022) |
| C065 | Rank backlog | TableSection.tsx SprintReview.tsx | MISSING | MISSING | MISSING | [GAP-023](04-GAP_REGISTER.md#gap-023) |
| C066 | Tạo/sửa sprint | TableSection.tsx SprintReview.tsx | MISSING | MISSING | MISSING | [GAP-023](04-GAP_REGISTER.md#gap-023) |
| C067 | Phân bổ và loại việc | TableSection.tsx SprintReview.tsx | MISSING | MISSING | MISSING | [GAP-023](04-GAP_REGISTER.md#gap-023) |
| C068 | Start | TableSection.tsx SprintReview.tsx | MISSING | MISSING | MISSING | [GAP-023](04-GAP_REGISTER.md#gap-023) |
| C069 | Complete và chuyển việc dở | TableSection.tsx SprintReview.tsx | MISSING | MISSING | MISSING | [GAP-023](04-GAP_REGISTER.md#gap-023) |
| C070 | Calendar tháng/tuần và ngày đông | KiboCalendar.tsx SprintReview.tsx | PARTIAL | PARTIAL | PARTIAL | [GAP-024](04-GAP_REGISTER.md#gap-024) |
| C071 | Timeline | KiboCalendar.tsx SprintReview.tsx | PARTIAL | PARTIAL | PARTIAL | [GAP-024](04-GAP_REGISTER.md#gap-024) |
| C072 | Sửa schedule trên Timeline | KiboCalendar.tsx SprintReview.tsx | MISSING | MISSING | MISSING | [GAP-024](04-GAP_REGISTER.md#gap-024) |
| C073 | Cycle time | DashboardViews.tsx | MISSING | MISSING | MISSING | [GAP-025](04-GAP_REGISTER.md#gap-025) |
| C074 | Lead time | DashboardViews.tsx | MISSING | MISSING | MISSING | [GAP-025](04-GAP_REGISTER.md#gap-025) |
| C075 | CFD | DashboardViews.tsx | MISSING | MISSING | MISSING | [GAP-025](04-GAP_REGISTER.md#gap-025) |
| C076 | Burndown | DashboardViews.tsx | MISSING | MISSING | MISSING | [GAP-025](04-GAP_REGISTER.md#gap-025) |
| C077 | Workload theo ngưỡng | DashboardViews.tsx | MISSING | MISSING | MISSING | [GAP-025](04-GAP_REGISTER.md#gap-025) |
| C078 | Rule CRUD và toggle | routes.ts Board.tsx | MISSING | MISSING | MISSING | [GAP-026](04-GAP_REGISTER.md#gap-026) |
| C079 | Lịch sử thực thi | routes.ts Board.tsx | MISSING | MISSING | MISSING | [GAP-026](04-GAP_REGISTER.md#gap-026) |
| C080 | Quản lý template | routes.ts Board.tsx | MISSING | MISSING | MISSING | [GAP-026](04-GAP_REGISTER.md#gap-026) |
| C081 | Tạo task từ template | routes.ts Board.tsx | MISSING | MISSING | MISSING | [GAP-026](04-GAP_REGISTER.md#gap-026) |
| C082 | Recurring CRUD | routes.ts Board.tsx | MISSING | MISSING | MISSING | [GAP-026](04-GAP_REGISTER.md#gap-026) |
| C083 | Schema custom fields | TaskDetail.tsx | MISSING | MISSING | MISSING | [GAP-027](04-GAP_REGISTER.md#gap-027) |
| C084 | Giá trị trên task | TaskDetail.tsx | MISSING | MISSING | MISSING | [GAP-027](04-GAP_REGISTER.md#gap-027) |
| C085 | Export CSV/PDF | TableSection.tsx | MISSING | MISSING | MISSING | [GAP-028](04-GAP_REGISTER.md#gap-028) |
| C086 | Tạo theo cột | Board.tsx L158–189 TaskDetail.tsx L227–260 · probe | PARTIAL | PARTIAL | PARTIAL | [GAP-029](04-GAP_REGISTER.md#gap-029) |
| C087 | Sửa title | Board.tsx L158–189 TaskDetail.tsx L227–260 · probe | COMPLETE | PARTIAL | PARTIAL | [GAP-029](04-GAP_REGISTER.md#gap-029) |
| C088 | Sửa description và preview | Board.tsx L158–189 TaskDetail.tsx L227–260 · probe | MISSING | MISSING | MISSING | [GAP-029](04-GAP_REGISTER.md#gap-029) |
| C089 | Tìm/gán hoặc gỡ assignee | Board.tsx L158–189 TaskDetail.tsx L227–260 · probe | MISSING | MISSING | MISSING | [GAP-029](04-GAP_REGISTER.md#gap-029) |
| C090 | Chọn priority | Board.tsx L158–189 TaskDetail.tsx L227–260 · probe | MISSING | MISSING | MISSING | [GAP-029](04-GAP_REGISTER.md#gap-029) |
| C091 | Sửa start/due | Board.tsx L158–189 TaskDetail.tsx L227–260 · probe | PARTIAL | PARTIAL | PARTIAL | [GAP-029](04-GAP_REGISTER.md#gap-029) |
| C092 | Mở từ thân thẻ | Board.tsx L158–189 TaskDetail.tsx L227–260 · probe | COMPLETE | COMPLETE | COMPLETE | [GAP-029](04-GAP_REGISTER.md#gap-029) |
| C093 | Kéo pointer chuyển cột khi không lọc | components/kibo-ui/kanban/index.tsx L71,240,337 TaskDetail.tsx · planning và filtered drag | COMPLETE | COMPLETE | COMPLETE | [GAP-030](04-GAP_REGISTER.md#gap-030) |
| C094 | Kéo touch khi không lọc | components/kibo-ui/kanban/index.tsx L71,240,337 TaskDetail.tsx · planning và filtered drag | COMPLETE | COMPLETE | COMPLETE | [GAP-030](04-GAP_REGISTER.md#gap-030) |
| C095 | Kéo bằng phím và Esc khi không lọc | components/kibo-ui/kanban/index.tsx L71,240,337 TaskDetail.tsx · planning và filtered drag | COMPLETE | COMPLETE | COMPLETE | [GAP-030](04-GAP_REGISTER.md#gap-030) |
| C096 | Sắp thứ tự và khóa kéo khi lọc/chưa tải đủ | components/kibo-ui/kanban/index.tsx L71,240,337 TaskDetail.tsx · planning và filtered drag | PARTIAL | INCONSISTENT | INCONSISTENT | [GAP-030](04-GAP_REGISTER.md#gap-030) |
| C097 | Undo sau ghi | components/kibo-ui/kanban/index.tsx L71,240,337 TaskDetail.tsx · planning và filtered drag | MISSING | MISSING | MISSING | [GAP-030](04-GAP_REGISTER.md#gap-030) |
| C098 | Conflict và remote delete | components/kibo-ui/kanban/index.tsx L71,240,337 TaskDetail.tsx · planning và filtered drag | MISSING | MISSING | MISSING | [GAP-030](04-GAP_REGISTER.md#gap-030) |
| C099 | Board reconnect/reconcile | components/kibo-ui/kanban/index.tsx L71,240,337 TaskDetail.tsx · planning và filtered drag | MISSING | MISSING | MISSING | [GAP-030](04-GAP_REGISTER.md#gap-030) |
| C100 | Archive | Inbox.tsx product/index.tsx | MISSING | MISSING | MISSING | [GAP-031](04-GAP_REGISTER.md#gap-031) |
| C101 | Duyệt và restore | Inbox.tsx product/index.tsx | MISSING | MISSING | MISSING | [GAP-031](04-GAP_REGISTER.md#gap-031) |
| C102 | Xóa vĩnh viễn | Inbox.tsx product/index.tsx | MISSING | MISSING | MISSING | [GAP-031](04-GAP_REGISTER.md#gap-031) |
| C103 | Catalog label | TableSection.tsx fixtures.ts | MISSING | MISSING | MISSING | [GAP-032](04-GAP_REGISTER.md#gap-032) |
| C104 | Gán và gỡ nhiều label | TableSection.tsx fixtures.ts | MISSING | MISSING | MISSING | [GAP-032](04-GAP_REGISTER.md#gap-032) |
| C105 | Issue type và story points | TaskDetail.tsx | MISSING | MISSING | MISSING | [GAP-033](04-GAP_REGISTER.md#gap-033) |
| C106 | Blocks/blocked by và điều hướng | TaskDetail.tsx | MISSING | MISSING | MISSING | [GAP-033](04-GAP_REGISTER.md#gap-033) |
| C107 | Đọc và gửi comment | TaskDetail.tsx CommentReactions.tsx | PARTIAL | PARTIAL | PARTIAL | [GAP-034](04-GAP_REGISTER.md#gap-034) |
| C108 | Mention có metadata | TaskDetail.tsx CommentReactions.tsx | MISSING | MISSING | MISSING | [GAP-034](04-GAP_REGISTER.md#gap-034) |
| C109 | Sửa/xóa theo quyền | TaskDetail.tsx CommentReactions.tsx | MISSING | MISSING | MISSING | [GAP-034](04-GAP_REGISTER.md#gap-034) |
| C110 | Reaction | TaskDetail.tsx CommentReactions.tsx | COMPLETE | NOT_VERIFIED | PARTIAL | [GAP-034](04-GAP_REGISTER.md#gap-034) |
| C111 | Tick và progress checklist | TaskDetail.tsx suggestions.ts · morning | PARTIAL | PARTIAL | PARTIAL | [GAP-035](04-GAP_REGISTER.md#gap-035) |
| C112 | CRUD và reorder item | TaskDetail.tsx suggestions.ts · morning | MISSING | MISSING | MISSING | [GAP-035](04-GAP_REGISTER.md#gap-035) |
| C113 | Xem và bật/tắt watch | TaskDetail.tsx suggestions.ts · morning | MISSING | MISSING | MISSING | [GAP-035](04-GAP_REGISTER.md#gap-035) |
| C114 | Upload có quota | TaskDetail.tsx | MISSING | MISSING | MISSING | [GAP-036](04-GAP_REGISTER.md#gap-036) |
| C115 | Danh sách, preview và download | TaskDetail.tsx | MISSING | MISSING | MISSING | [GAP-036](04-GAP_REGISTER.md#gap-036) |
| C116 | Xóa attachment | TaskDetail.tsx | MISSING | MISSING | MISSING | [GAP-036](04-GAP_REGISTER.md#gap-036) |
| C117 | Task activity | Board.tsx TaskDetail.tsx | MISSING | MISSING | MISSING | [GAP-037](04-GAP_REGISTER.md#gap-037) |
| C118 | Presence board | Board.tsx TaskDetail.tsx | PARTIAL | NOT_VERIFIED | PARTIAL | [GAP-037](04-GAP_REGISTER.md#gap-037) |
| C119 | Danh sách và đăng ký kho | WorkspaceSettings.tsx Repositories · settings-actions | PARTIAL | PARTIAL | PARTIAL | [GAP-038](04-GAP_REGISTER.md#gap-038) |
| C120 | Rotate | WorkspaceSettings.tsx Repositories · settings-actions | COMPLETE | PARTIAL | PARTIAL | [GAP-038](04-GAP_REGISTER.md#gap-038) |
| C121 | Secret panel và hướng dẫn | WorkspaceSettings.tsx Repositories · settings-actions | MISSING | MISSING | MISSING | [GAP-038](04-GAP_REGISTER.md#gap-038) |
| C122 | Badge và tương quan task | TaskDetail.tsx Runs.tsx PipelineEvidence.tsx | PARTIAL | PARTIAL | PARTIAL | [GAP-039](04-GAP_REGISTER.md#gap-039) |
| C123 | Danh sách commit và branch | TaskDetail.tsx Runs.tsx PipelineEvidence.tsx | MISSING | MISSING | MISSING | [GAP-039](04-GAP_REGISTER.md#gap-039) |
| C124 | PR page và review | TaskDetail.tsx Runs.tsx PipelineEvidence.tsx | PARTIAL | PARTIAL | PARTIAL | [GAP-039](04-GAP_REGISTER.md#gap-039) |
| C125 | CI run và check/log link | TaskDetail.tsx Runs.tsx PipelineEvidence.tsx | PARTIAL | PARTIAL | PARTIAL | [GAP-039](04-GAP_REGISTER.md#gap-039) |
| C126 | Duyệt cluster | Runs.tsx | MISSING | MISSING | MISSING | [GAP-040](04-GAP_REGISTER.md#gap-040) |
| C127 | Yêu cầu phân cụm | Runs.tsx | MISSING | MISSING | MISSING | [GAP-040](04-GAP_REGISTER.md#gap-040) |
| C128 | Claim/help/transfer/accept | FailureOwner.tsx failure.ts FAILURE_OWNERSHIP.md · morning | PROTOTYPE_ONLY | PROTOTYPE_ONLY | PROTOTYPE_ONLY | [GAP-041](04-GAP_REGISTER.md#gap-041) |
| C129 | Lịch sử trách nhiệm riêng | FailureOwner.tsx failure.ts FAILURE_OWNERSHIP.md · morning | PROTOTYPE_ONLY | PROTOTYPE_ONLY | PROTOTYPE_ONLY | [GAP-041](04-GAP_REGISTER.md#gap-041) |
| C130 | Log step thô và timeline STOMP | PipelineEvidence.tsx Runs.tsx FailureOwner.tsx · morning | PROTOTYPE_ONLY | PROTOTYPE_ONLY | PROTOTYPE_ONLY | [GAP-042](04-GAP_REGISTER.md#gap-042) |
| C131 | Gửi bản sửa và đổi trạng thái run | PipelineEvidence.tsx Runs.tsx FailureOwner.tsx · morning | PROTOTYPE_ONLY | PROTOTYPE_ONLY | PROTOTYPE_ONLY | [GAP-042](04-GAP_REGISTER.md#gap-042) |
| C132 | Tạo summary | TaskDetail.tsx Triage.tsx | MISSING | MISSING | MISSING | [GAP-043](04-GAP_REGISTER.md#gap-043) |
| C133 | Sửa và bỏ bản tóm tắt | TaskDetail.tsx Triage.tsx | MISSING | MISSING | MISSING | [GAP-043](04-GAP_REGISTER.md#gap-043) |
| C134 | Sinh draft | Board.tsx routes.ts | MISSING | MISSING | MISSING | [GAP-044](04-GAP_REGISTER.md#gap-044) |
| C135 | Duyệt và tạo board | Board.tsx routes.ts | MISSING | MISSING | MISSING | [GAP-044](04-GAP_REGISTER.md#gap-044) |
| C136 | Request fix và lý do rỗng | Triage.tsx suggestions.ts · morning | PARTIAL | PARTIAL | PARTIAL | [GAP-045](04-GAP_REGISTER.md#gap-045) |
| C137 | Xem diff khi có | Triage.tsx suggestions.ts · morning | COMPLETE | COMPLETE | COMPLETE | [GAP-045](04-GAP_REGISTER.md#gap-045) |
| C138 | Copy Markdown và MCP | Triage.tsx suggestions.ts · morning | COMPLETE | NOT_VERIFIED | PARTIAL | [GAP-045](04-GAP_REGISTER.md#gap-045) |
| C139 | Sinh checklist và thêm có xác nhận | Triage.tsx suggestions.ts · morning | PARTIAL | PARTIAL | PARTIAL | [GAP-045](04-GAP_REGISTER.md#gap-045) |
| C140 | Mở chat và stream | product/index.tsx shell | MISSING | MISSING | MISSING | [GAP-046](04-GAP_REGISTER.md#gap-046) |
| C141 | Hỏi đáp dự án | product/index.tsx shell | MISSING | MISSING | MISSING | [GAP-046](04-GAP_REGISTER.md#gap-046) |
| C142 | Breakdown và duyệt tạo task | product/index.tsx shell | MISSING | MISSING | MISSING | [GAP-046](04-GAP_REGISTER.md#gap-046) |
| C143 | Mở bell và đánh dấu đọc | Inbox.tsx notices.ts · morning, recovery | COMPLETE | COMPLETE | COMPLETE | [GAP-047](04-GAP_REGISTER.md#gap-047) |
| C144 | Mark all và unread count | Inbox.tsx notices.ts · morning, recovery | COMPLETE | PARTIAL | PARTIAL | [GAP-047](04-GAP_REGISTER.md#gap-047) |
| C145 | Danh sách phân trang | Inbox.tsx notices.ts · morning, recovery | PARTIAL | PARTIAL | PARTIAL | [GAP-047](04-GAP_REGISTER.md#gap-047) |
| C146 | Realtime và hồi phục | Inbox.tsx notices.ts · morning, recovery | PARTIAL | PARTIAL | PARTIAL | [GAP-047](04-GAP_REGISTER.md#gap-047) |
| C147 | Chuyển read → unread | Inbox.tsx Triage.tsx | PROTOTYPE_ONLY | PROTOTYPE_ONLY | PROTOTYPE_ONLY | [GAP-048](04-GAP_REGISTER.md#gap-048) |
| C148 | Notice checklist, handoff và retry giả | Inbox.tsx Triage.tsx | PROTOTYPE_ONLY | PROTOTYPE_ONLY | PROTOTYPE_ONLY | [GAP-048](04-GAP_REGISTER.md#gap-048) |
| C149 | In-app và email theo category | WorkspaceSettings.tsx Preferences Inbox.tsx | PARTIAL | PARTIAL | PARTIAL | [GAP-049](04-GAP_REGISTER.md#gap-049) |
| C150 | Digest time/zone và preview | WorkspaceSettings.tsx Preferences Inbox.tsx | PARTIAL | NOT_VERIFIED | PARTIAL | [GAP-049](04-GAP_REGISTER.md#gap-049) |
| C151 | Mute task | WorkspaceSettings.tsx Preferences Inbox.tsx | COMPLETE | PARTIAL | PARTIAL | [GAP-049](04-GAP_REGISTER.md#gap-049) |
| C152 | Mute board | WorkspaceSettings.tsx Preferences Inbox.tsx | MISSING | MISSING | MISSING | [GAP-049](04-GAP_REGISTER.md#gap-049) |
| C153 | Tạo đích Slack/Discord/Teams | WorkspaceSettings.tsx Channels · recovery | MISSING | MISSING | MISSING | [GAP-050](04-GAP_REGISTER.md#gap-050) |
| C154 | Chỉnh event và enabled | WorkspaceSettings.tsx Channels · recovery | PARTIAL | PARTIAL | PARTIAL | [GAP-050](04-GAP_REGISTER.md#gap-050) |
| C155 | Xóa đích | WorkspaceSettings.tsx Channels · recovery | MISSING | MISSING | MISSING | [GAP-050](04-GAP_REGISTER.md#gap-050) |
| C156 | Test lỗi rồi thử lại | WorkspaceSettings.tsx Channels · recovery | COMPLETE | COMPLETE | COMPLETE | [GAP-050](04-GAP_REGISTER.md#gap-050) |
| C157 | Dashboard C tổng hợp và drill-down | DashboardViews.tsx L65–79,161,208 Runs.tsx L13–21 | PROTOTYPE_ONLY | PROTOTYPE_ONLY | PROTOTYPE_ONLY | [GAP-051](04-GAP_REGISTER.md#gap-051) |
| C158 | Review queue cá nhân và tập run liên task | DashboardViews.tsx L65–79,161,208 Runs.tsx L13–21 | PROTOTYPE_ONLY | PROTOTYPE_ONLY | PROTOTYPE_ONLY | [GAP-051](04-GAP_REGISTER.md#gap-051) |
| C159 | Pin, seen, layout và ẩn widget | DashboardViews.tsx usePreference · extra | PROTOTYPE_ONLY | PROTOTYPE_ONLY | PROTOTYPE_ONLY | [GAP-052](04-GAP_REGISTER.md#gap-052) |
| C160 | Hit area, contrast và focus qua lớp phủ | TableSection.tsx index.css · matrix/extra | NOT_VERIFIED | NOT_VERIFIED | NOT_VERIFIED | [GAP-053](04-GAP_REGISTER.md#gap-053) |
| C161 | Chờ/rỗng/retry | product/index.tsx Demo.tsx | PARTIAL | PARTIAL | PARTIAL | [GAP-054](04-GAP_REGISTER.md#gap-054) |
| C162 | Field errors và rate limit | product/index.tsx Demo.tsx | MISSING | MISSING | MISSING | [GAP-054](04-GAP_REGISTER.md#gap-054) |
| C163 | Fallback lỗi route và quyền | product/index.tsx Demo.tsx | MISSING | MISSING | MISSING | [GAP-054](04-GAP_REGISTER.md#gap-054) |
| C164 | Harness so sánh cũ | tests/table.mjs review-axe.mjs triage-matrix.mjs · runtime | NOT_APPLICABLE | NOT_APPLICABLE | NOT_APPLICABLE | [GAP-055](04-GAP_REGISTER.md#gap-055) |
| C165 | Edit profile, đổi mật khẩu và revoke others từ web | routes.ts WorkspaceSettings.tsx | NOT_APPLICABLE | NOT_APPLICABLE | NOT_APPLICABLE | [GAP-056](04-GAP_REGISTER.md#gap-056) |
| C166 | Thiết bị push, DND, mutes và delete notice | WorkspaceSettings.tsx Inbox.tsx | NOT_APPLICABLE | NOT_APPLICABLE | NOT_APPLICABLE | [GAP-057](04-GAP_REGISTER.md#gap-057) |
| C167 | Gate restricted demo và bằng chứng live | product/index.tsx Demo.tsx | NOT_VERIFIED | NOT_VERIFIED | NOT_VERIFIED | [GAP-058](04-GAP_REGISTER.md#gap-058) |
