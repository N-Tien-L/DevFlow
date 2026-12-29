# 01 · DevFlow — quyết định trước design freeze

> **Cập nhật 28/12/2026.** Số liệu và kết luận dưới đây đo tại `91d6d5c1`. Kết quả kiểm lại với develop hiện tại nằm ở [13-DEVELOP_PARITY](13-DEVELOP_PARITY.md).

**NO-GO cho freeze toàn sản phẩm và thay frontend.** Có thể tiếp tục dùng Direction C và các bố cục đã duyệt làm nền cho phần còn thiếu. Quyết định cần chốt trước là cách vào sản phẩm, quyền thật, xử lý xung đột task, lifecycle sprint, đường vào chat và ranh giới dữ liệu CI/dashboard.

## Mốc kiểm tra · 22/12/2026

`git fetch origin` thành công. Đọc object của develop trực tiếp, không checkout hoặc tích hợp.

| Mốc | Kết quả |
|---|---|
| Nhánh hiện tại | feature/devflow-ui-prototype |
| HEAD | `a20a597715ab81f264e39ea872e0e7e6154540de` |
| origin/develop | `91d6d5c1f8c4d4921d3f214111c8d407b7891747` |
| Merge base | `8aa42ec131441d523938eb2a4f9f22d2f7924eb0` |
| HEAD...origin/develop | 1 ahead · 25 behind |
| Merge base → develop | backend 385 file (+39.001/−1.802), frontend 52 file (+6.329/−142) |
| Merge base → HEAD | Không có thay đổi trong backend/ hoặc frontend/ |

**Delta ảnh hưởng trực tiếp** — 3cfbb1e thêm workspace settings, audit export và xóa. f60a75a đổi registration, refresh rotation và reuse. 13318ed thêm MFA/TOTP và browser sessions. 065ccdf thêm nền mobile M-003. 975467d, 0141087 và 4d32130 sửa CI summary/clustering, breakdown/routing, Q&A/grounding. d7a0d6a và dd24f91 liên quan kiểm thử, concurrency và hạ tầng. Không suy ra route mới từ commit backend.

## Dashboard quyết định

| Trục | COMPLETE hoặc đã đo | Diễn giải |
|---|---|---|
| Screen parity | 0/21 (0%) | 8 có bề mặt tương ứng một phần, 13 thiếu. Không tính wildcard, modal hay tab lần nữa |
| Biểu diễn hành vi | 20/153 (13,1%) | 35 một phần, 97 thiếu, 1 chưa xác minh |
| Functional | 11/153 (7,2%) | 40 một phần, 97 thiếu, 4 mâu thuẫn, 1 chưa xác minh |
| Interaction | 11/153 (7,2%) | 32 một phần, 97 thiếu, 4 mâu thuẫn, 9 chưa xác minh |
| Critical journey | 2/16 (12,5%) | 8 một phần, 6 thiếu. 7/7 script scenario sau retry có mục tiêu hẹp hơn |
| Edge-state | 24/226 (10,6%) | 25 một phần, 75 thiếu, 4 mâu thuẫn, 98 chưa xác minh. 14 ô không áp dụng |
| Responsive verification | 50/50 (100%) | 10 bề mặt × 5 cỡ có đo, chưa bao gồm màn thiếu. Khi nhân 2 locale × 2 theme đạt 170/200 (85%) |

Tỷ lệ theo bộ kiểm kê hữu hạn, không phải % hoàn thành dự án. 153 hành vi web gồm cả kiểm tra UX ảnh hưởng khả năng dùng sản phẩm. Ngoài ra có 9 hành vi chỉ có ở prototype, 4 mục không áp dụng cho parity web và 1 gate demo chưa xác minh. Tổng 167 dòng đối chiếu. Không lấy component làm đơn vị hoặc cộng PARTIAL vào COMPLETE.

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


**57 finding sản phẩm** gồm 15 P0, 37 P1, 3 P2, 2 P3. Cộng riêng GAP-058 là 58 finding, 16 P0. Một finding có thể đại diện nhiều hành vi. Phân loại dựa trên nguy cơ mất nghiệp vụ khi thay UI, không phải số sự cố đang xảy ra trên hệ thống thật.

### Lý do dừng freeze

- Người dùng mới không thể đi từ đăng ký, xác minh, login/MFA đến workspace và board đầu. M chưa được tách đúng khỏi A/O khi xem tích hợp. Duyệt GAP-001–004,009–011 trước.
- Board thiếu cấu hình và sprint lifecycle. Form task mất trường và cho kéo khi lọc, thiếu xử lý phiên bản cạnh tranh. Chat toàn app chưa có. Xem GAP-019,023,029–030,046.
- Người xử lý CI, gửi bản sửa, log, thông báo và hàng chờ review có phần chỉ là dữ liệu mẫu. Không thể hứa lưu trạng thái hoặc báo toàn workspace nếu chỉ có tập đã tải. Xem GAP-041–042,048,051.
- Chưa có bằng chứng split live. Demo restricted không thay thế full parity. Cần gate riêng GAP-058.

### Đối chiếu kết luận cũ

COMPONENT_DECISIONS duyệt 8/8 bố cục. Giữ Dashboard C, Kanban A, Detail A, List A, Calendar và Sprint B, các view AI, inbox và settings cùng DESIGN_SYSTEM. Không đổi token, theme hay phân cấp chỉ vì thiếu route. UX_REVIEW và REPORT mô tả vòng review trước, không đảm bảo toàn bộ script hiện tại xanh. PRODUCT_GAPS còn đúng về CI ownership nhưng có trước MFA, session, workspace lifecycle và M-003. FRONTEND_MIGRATION_PLAN, SCENARIOS và FAILURE_OWNERSHIP là đầu vào cho kế hoạch, không phải bằng chứng implementation. Wireframes README, GAP-ANALYSIS và preview là tư liệu đối chiếu route, không tính là #product. Runtime mới quan sát 3 script lỗi sau retry và 56 trường hợp axe cần xem tay.

### Hồ sơ để review

- [PRODUCTION CAPABILITY INVENTORY](02-PRODUCTION_CAPABILITY_INVENTORY.md)
- [COVERAGE MATRIX](03-COVERAGE_MATRIX.md)
- [GAP REGISTER](04-GAP_REGISTER.md)
- [UX RUNTIME AUDIT](05-UX_RUNTIME_AUDIT.md)
- [PROTOTYPE COMPLETION PLAN](06-PROTOTYPE_COMPLETION_PLAN.md)
- [BACKEND AND SPEC DEPENDENCIES](07-BACKEND_AND_SPEC_DEPENDENCIES.md)
- [DESIGN FREEZE CHECKLIST](08-DESIGN_FREEZE_CHECKLIST.md)

Bằng chứng gồm [HTTP](evidence/http.md), [UI và API](evidence/surfaces.md), [spec và test](evidence/contracts.md), [Playwright](evidence/runtime.md) và [50 phép đo](evidence/viewport.jsonl). Không có ảnh chứa dữ liệu nhận dạng. Chỉ audit tĩnh ở production, runtime ở gallery. Chưa kiểm thử deployment, backend thật, Expo, browser khác, công nghệ hỗ trợ hoặc tải lớn. Không có phê duyệt hoãn mới.
