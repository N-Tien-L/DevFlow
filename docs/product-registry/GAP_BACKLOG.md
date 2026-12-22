<!-- GENERATED FILE — do not edit tables by hand. Source: docs/product-registry/data/gaps. Run: node docs/product-registry/scripts/generate.mjs -->
# Gap Backlog

> 60 gap records total: 59 full-product gaps (GAP-001–GAP-057 plus registry-discovered GAP-059/GAP-060) and 1 restricted-demo gate (GAP-058). Existing GAP-IDs, findings and history are preserved; lifecycle updates are recorded here and in `data/gaps.json`. A gap is not closed because a file/component exists — closing requires verification evidence.

## Lifecycle summary (full product)

| Lifecycle | Count |
|---|---|
| DEFERRED | 6 |
| OPEN | 2 |
| PARTIALLY_RESOLVED | 51 |

| Priority | Count |
|---|---|
| P0 | 15 |
| P1 | 39 |
| P2 | 3 |
| P3 | 2 |

## Full-product gap index

| GAP | Priority | Module | Title | Lifecycle | Next | Screens | Dependencies |
|---|---|---|---|---|---|---|---|
| GAP-001 | P0 | auth | Đăng nhập và đăng ký an toàn | PARTIALLY_RESOLVED | RESTORE | SCR-AUTH-001, SCR-AUTH-002 | — |
| GAP-002 | P0 | auth | Đăng nhập OAuth và quay về an toàn | PARTIALLY_RESOLVED | ALIGN | SCR-AUTH-003 | — |
| GAP-003 | P0 | auth | Chặn truy cập cho tới khi hoàn tất MFA | PARTIALLY_RESOLVED | PRESERVE | SCR-AUTH-007 | — |
| GAP-004 | P0 | auth | Giữ phiên, kết thúc và quay lại đúng ngữ cảnh | PARTIALLY_RESOLVED | ALIGN | SCR-AUTH-001, SCR-SHELL-001 | — |
| GAP-009 | P0 | workspace | Vào workspace và board đầu tiên | PARTIALLY_RESOLVED | MERGE | SCR-WORK-001, SCR-WORK-002, SCR-BOARD-001 | — |
| GAP-010 | P0 | workspace | Nhận và duyệt lời mời | PARTIALLY_RESOLVED | PRESERVE | SCR-WORK-008 | — |
| GAP-011 | P0 | workspace | Áp đúng quyền đọc và ghi từng vai | PARTIALLY_RESOLVED | EXTEND | SCR-WORK-003, SCR-WORK-006, SCR-WORK-007 | — |
| GAP-019 | P0 | board | Quản lý cấu trúc board | PARTIALLY_RESOLVED | EXTEND | SCR-BOARD-002, SCR-BOARD-012 | — |
| GAP-023 | P0 | gitci | Xếp hạng và điều hành sprint | PARTIALLY_RESOLVED | EXTEND | SCR-BOARD-003 | — |
| GAP-029 | P0 | gitci | Tạo và chỉnh sửa đầy đủ task | PARTIALLY_RESOLVED | EXTEND | SCR-BOARD-007, SCR-BOARD-008 | — |
| GAP-030 | P0 | gitci | Giữ đúng thứ tự và dữ liệu khi có thay đổi đồng thời | PARTIALLY_RESOLVED | EXTEND | SCR-BOARD-002, SCR-BOARD-007 | — |
| GAP-041 | P0 | workspace | Phân biệt attribution với trách nhiệm xử lý | DEFERRED | DEFER | SCR-GITCI-001, SCR-GITCI-002 | — |
| GAP-042 | P0 | gitci | Phân biệt bằng chứng provider với mô phỏng run | PARTIALLY_RESOLVED | ALIGN | SCR-GITCI-001, SCR-GITCI-002 | — |
| GAP-046 | P0 | ai | Hỏi đáp dự án và breakdown qua chat | PARTIALLY_RESOLVED | REUSE | SCR-AI-001 | — |
| GAP-051 | P0 | workspace | Đặt đúng phạm vi số liệu và hàng đợi | DEFERRED | DEFER | SCR-DASH-001 | — |
| GAP-005 | P1 | auth | Xác minh email và khôi phục mật khẩu | PARTIALLY_RESOLVED | PRESERVE | SCR-AUTH-004, SCR-AUTH-005, SCR-AUTH-006 | — |
| GAP-006 | P1 | auth | Quản lý hồ sơ và phương thức đăng nhập | PARTIALLY_RESOLVED | ALIGN | SCR-ACCT-001 | — |
| GAP-007 | P1 | auth | Thiết lập MFA và thu hồi phiên | PARTIALLY_RESOLVED | ALIGN | SCR-ACCT-001 | — |
| GAP-008 | P1 | auth | Quản lý PAT cho MCP | PARTIALLY_RESOLVED | PRESERVE | SCR-ACCT-001 | — |
| GAP-012 | P1 | workspace | Quản lý đầy đủ vòng đời thành viên | PARTIALLY_RESOLVED | EXTEND | SCR-WORK-003 | — |
| GAP-013 | P1 | workspace | Cấu hình và xóa workspace có kiểm soát | PARTIALLY_RESOLVED | REUSE | SCR-WORK-004 | — |
| GAP-014 | P1 | workspace | Điều tra và xuất nhật ký | PARTIALLY_RESOLVED | REUSE | SCR-WORK-005 | — |
| GAP-015 | P1 | workspace | Tìm task qua workspace và mở sâu từ mọi trang | PARTIALLY_RESOLVED | EXTEND | SCR-AI-002, SCR-SHELL-001 | — |
| GAP-016 | P1 | shell | Bảo toàn shortcut, theme và ngôn ngữ | PARTIALLY_RESOLVED | EXTEND | SCR-SHELL-001, SCR-BOARD-016 | — |
| GAP-017 | P1 | ai | Xem việc được giao trên nhiều board | PARTIALLY_RESOLVED | EXTEND | SCR-BOARD-006 | — |
| GAP-018 | P1 | dashboard | Đọc tiến độ và lịch sử board | PARTIALLY_RESOLVED | EXTEND | SCR-DASH-001, SCR-BOARD-002 | — |
| GAP-020 | P1 | task | Quản lý vòng đời board | PARTIALLY_RESOLVED | REUSE | SCR-BOARD-011 | — |
| GAP-021 | P1 | gitci | Dùng cùng điều kiện lọc và preset | PARTIALLY_RESOLVED | EXTEND | SCR-BOARD-002 | — |
| GAP-022 | P1 | gitci | Preview và thực hiện thao tác hàng loạt | PARTIALLY_RESOLVED | EXTEND | SCR-BOARD-002, SCR-BOARD-003 | — |
| GAP-024 | P1 | gitci | Điều chỉnh lịch theo khoảng ngày | PARTIALLY_RESOLVED | EXTEND | SCR-BOARD-002, SCR-BOARD-003 | — |
| GAP-025 | P1 | gitci | Phân tích hiệu suất và tải | PARTIALLY_RESOLVED | REUSE | SCR-BOARD-004 | — |
| GAP-026 | P1 | board | Quản trị quy tắc, mẫu và lịch lặp | PARTIALLY_RESOLVED | REUSE | SCR-BOARD-005 | — |
| GAP-027 | P1 | board | Dùng custom fields đúng kiểu | PARTIALLY_RESOLVED | REUSE | SCR-BOARD-015, SCR-BOARD-007 | — |
| GAP-028 | P1 | board | Xuất board theo phạm vi | PARTIALLY_RESOLVED | REUSE | SCR-BOARD-002 | — |
| GAP-031 | P1 | notification | Lưu trữ, phục hồi và xóa task | PARTIALLY_RESOLVED | REUSE | SCR-BOARD-013, SCR-BOARD-007 | — |
| GAP-032 | P1 | task | Quản lý và gán nhiều nhãn | PARTIALLY_RESOLVED | EXTEND | SCR-BOARD-014, SCR-BOARD-007 | — |
| GAP-033 | P1 | task | Quản lý loại việc, ước lượng và phụ thuộc | PARTIALLY_RESOLVED | EXTEND | SCR-BOARD-007 | — |
| GAP-034 | P1 | ai | Bảo toàn vòng đời bình luận và reaction | PARTIALLY_RESOLVED | EXTEND | SCR-BOARD-007 | — |
| GAP-035 | P1 | dashboard | Checklist thủ công và theo dõi | PARTIALLY_RESOLVED | EXTEND | SCR-BOARD-007 | — |
| GAP-036 | P1 | task | Quản lý tệp an toàn | PARTIALLY_RESOLVED | REUSE | SCR-BOARD-007 | — |
| GAP-037 | P1 | gitci | Lịch sử thay đổi và người đang xem | PARTIALLY_RESOLVED | EXTEND | SCR-BOARD-002, SCR-BOARD-007 | — |
| GAP-038 | P1 | gitci | Kết nối kho và bàn giao secret một lần | PARTIALLY_RESOLVED | EXTEND | SCR-WORK-006 | — |
| GAP-039 | P1 | gitci | Đọc đúng bằng chứng Git và CI theo task | PARTIALLY_RESOLVED | EXTEND | SCR-BOARD-007, SCR-GITCI-001 | — |
| GAP-040 | P1 | workspace | Phân cụm lỗi theo repository | PARTIALLY_RESOLVED | REUSE | SCR-GITCI-003 | — |
| GAP-043 | P1 | gitci | Tóm tắt task từ thread và Git | PARTIALLY_RESOLVED | REUSE | SCR-BOARD-007 | — |
| GAP-044 | P1 | ai | Đề xuất board và xác nhận lưu | PARTIALLY_RESOLVED | REUSE | SCR-BOARD-010 | — |
| GAP-045 | P1 | gitci | Suggested fix và checklist đúng attempt | PARTIALLY_RESOLVED | EXTEND | SCR-GITCI-002, SCR-BOARD-007 | — |
| GAP-047 | P1 | dashboard | Đồng bộ inbox của chính user | PARTIALLY_RESOLVED | EXTEND | SCR-NOTIF-001, SCR-NOTIF-002 | — |
| GAP-048 | P1 | ai | Chỉ cung cấp hành động lưu được | PARTIALLY_RESOLVED | ALIGN | SCR-NOTIF-002, SCR-GITCI-002 | — |
| GAP-049 | P1 | gitci | Điều khiển kênh và phạm vi mute | PARTIALLY_RESOLVED | EXTEND | SCR-NOTIF-003, SCR-NOTIF-002 | — |
| GAP-050 | P1 | gitci | Quản lý đích và loại sự kiện | PARTIALLY_RESOLVED | EXTEND | SCR-WORK-007 | — |
| GAP-054 | P1 | shell | Khôi phục lỗi và trạng thái chờ nhất quán | PARTIALLY_RESOLVED | EXTEND | SCR-SHELL-003 | — |
| GAP-052 | P2 | workspace | Chốt phạm vi lưu tuỳ biến | DEFERRED | DEFER | SCR-DASH-001 | — |
| GAP-053 | P2 | shell | Đóng kiểm tra accessibility còn mở | PARTIALLY_RESOLVED | EXTEND | SCR-BOARD-002, SCR-BOARD-007 | — |
| GAP-055 | P2 | gitci | Tách regression legacy khỏi product | DEFERRED | DEFER | SCR-ALT-002 | — |
| GAP-056 | P3 | auth | Quyết định đưa API M-003 lên web | DEFERRED | DEFER | SCR-ACCT-001 | — |
| GAP-057 | P3 | workspace | Chọn phạm vi mobile và inbox mở rộng | DEFERRED | DEFER | SCR-NOTIF-002, SCR-NOTIF-003 | — |
| GAP-059 | P1 | auth | Design drift: prototype auth illustration responsive behavior | OPEN | ALIGN | SCR-AUTH-001, SCR-AUTH-002 | DEC-017 |
| GAP-060 | P1 | task | Design/behavior drift: prototype task title and comment length limits | OPEN | ALIGN | SCR-BOARD-007 | DEC-023 |

## New gaps discovered during registry engineering

- **GAP-059** — design drift: prototype auth illustration responsive behavior vs production AuthLayout (DEC-017).
- **GAP-060** — design/behavior drift: prototype task title maxLength 160/comment 1500 vs production 255/5000 (DEC-023).

## Full-product gap records

### GAP-001 · P0 · Đăng nhập và đăng ký an toàn

- **Module:** auth · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** RESTORE
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-AUTH-001, SCR-AUTH-002
- **Related capabilities:** CAP-AUTH-001, CAP-AUTH-002, CAP-AUTH-004, CAP-AUTH-006
- **Related interactions:** INT-AUTH-001, INT-AUTH-002, INT-AUTH-004
- **Original finding:** Đăng nhập và đăng ký an toàn. — Đi thẳng vào dữ liệu mẫu, login rơi về dashboard. Hệ quả — Không thể duyệt cửa vào, dễ lộ trạng thái tài khoản.
- **Root cause / current snapshot:** Đi thẳng vào dữ liệu mẫu, login rơi về dashboard. Hệ quả — Không thể duyệt cửa vào, dễ lộ trạng thái tài khoản.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence; prototype: Prototype interaction exists (mock/local state)
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Tách guest shell. Thử challenge hỏng, email trùng cho phản hồi trung tính, 429 đếm lùi, đăng nhập hợp lệ chuyển đúng đích.
- **Verification requirement:** Cao · Playwright một phần (probe) + source.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-002 · P0 · Đăng nhập OAuth và quay về an toàn

- **Module:** auth · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** ALIGN
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-AUTH-003
- **Related capabilities:** CAP-AUTH-004, CAP-AUTH-006, CAP-IDENT-002
- **Related interactions:** —
- **Original finding:** Đăng nhập OAuth và quay về an toàn. — GitHub chỉ có ở kết nối repo, thiếu callback. Hệ quả — Nhầm kết nối kho với danh tính.
- **Root cause / current snapshot:** GitHub chỉ có ở kết nối repo, thiếu callback. Hệ quả — Nhầm kết nối kho với danh tính.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence; prototype: Prototype interaction exists (mock/local state)
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Dựng nút theo provider, callback hủy/hết hạn và exchange một lần. Provider tắt không có đường vào, từ chối vẫn về login.
- **Verification requirement:** Cao về source · runtime NOT_VERIFIED.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-003 · P0 · Chặn truy cập cho tới khi hoàn tất MFA

- **Module:** auth · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** PRESERVE
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-AUTH-007
- **Related capabilities:** CAP-AUTH-005
- **Related interactions:** INT-AUTH-003
- **Original finding:** Chặn truy cập cho tới khi hoàn tất MFA. — Thiếu challenge ở cả hai phương thức. Hệ quả — Có thể thiết kế sai thời điểm tạo phiên.
- **Root cause / current snapshot:** Thiếu challenge ở cả hai phương thức. Hệ quả — Có thể thiết kế sai thời điểm tạo phiên.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence; prototype: Prototype interaction exists (mock/local state)
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Mô phỏng TOTP và mã dự phòng. Sai, hết hạn, dùng lại hoặc hết lượt đều không mở app. Thành công mới trở về đích.
- **Verification requirement:** Cao về source · runtime NOT_VERIFIED.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-004 · P0 · Giữ phiên, kết thúc và quay lại đúng ngữ cảnh

- **Module:** auth · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** ALIGN
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-AUTH-001, SCR-SHELL-001
- **Related capabilities:** CAP-AUTH-001, CAP-AUTH-004, CAP-AUTH-006, CAP-WORK-009, CAP-SHELL-001, CAP-SHELL-003
- **Related interactions:** INT-AUTH-001, INT-AUTH-002, INT-AUTH-006, INT-AUTH-007, INT-SHELL-003, INT-A11Y-001, INT-A11Y-002, INT-A11Y-003
- **Original finding:** Giữ phiên, kết thúc và quay lại đúng ngữ cảnh. — Reset seed và hash cục bộ, không có logout hay expiry. Hệ quả — Mất deep link hoặc để lại dữ liệu của người trước.
- **Root cause / current snapshot:** Reset seed và hash cục bộ, không có logout hay expiry. Hệ quả — Mất deep link hoặc để lại dữ liệu của người trước.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence; prototype: Prototype interaction exists (mock/local state)
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Dựng pending refresh, expiry, logout. Thử URL ngoài và fragment nhạy cảm bị loại, URL task nội bộ phục hồi, đổi user xóa cache và subscription.
- **Verification requirement:** Cao về source · runtime NOT_VERIFIED.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-009 · P0 · Vào workspace và board đầu tiên

- **Module:** workspace · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** MERGE
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-WORK-001, SCR-WORK-002, SCR-BOARD-001
- **Related capabilities:** CAP-WORK-001, CAP-WORK-009, CAP-BOARD-001
- **Related interactions:** INT-AUTH-009, INT-WORK-001
- **Original finding:** Vào workspace và board đầu tiên. — Ba scope cố định, bảng trống chỉ dẫn về Platform. Hệ quả — Người dùng mới không thể bắt đầu.
- **Root cause / current snapshot:** Ba scope cố định, bảng trống chỉ dẫn về Platform. Hệ quả — Người dùng mới không thể bắt đầu.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence; prototype: Prototype interaction exists (mock/local state)
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Dựng picker tìm workspace, tạo workspace rồi board và seed cột từ rỗng. Tên trùng giữ form, đổi scope không rò dữ liệu.
- **Verification requirement:** Cao · Playwright một phần (probe, keyboard-search-settings) + source.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-010 · P0 · Nhận và duyệt lời mời

- **Module:** workspace · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** PRESERVE
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-WORK-008
- **Related capabilities:** CAP-WORK-004
- **Related interactions:** INT-AUTH-008
- **Original finding:** Nhận và duyệt lời mời. — Chỉ mô phỏng bên gửi. Hệ quả — Thành viên không thể gia nhập.
- **Root cause / current snapshot:** Chỉ mô phỏng bên gửi. Hệ quả — Thành viên không thể gia nhập.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence; prototype: Prototype interaction exists (mock/local state)
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Dựng accept sau login, sai tài khoản, expired/revoked, nhận đúng một lần vào workspace, bỏ dữ liệu nhạy cảm khỏi URL.
- **Verification requirement:** Cao về source · runtime NOT_VERIFIED.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-011 · P0 · Áp đúng quyền đọc và ghi từng vai

- **Module:** workspace · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** EXTEND
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-WORK-003, SCR-WORK-006, SCR-WORK-007
- **Related capabilities:** CAP-WORK-003, CAP-WORK-005, CAP-WORK-006, CAP-WORK-008, CAP-GITCI-001, CAP-GITCI-004
- **Related interactions:** INT-WORK-002, INT-WORK-004, INT-WORK-005, INT-NOTIF-007
- **Original finding:** Áp đúng quyền đọc và ghi từng vai. — Chỉ Owner/Member. Member thấy tên repo và kênh read-only, không có nhánh Admin. Hệ quả — Thiết kế có thể làm lộ cấu hình quản trị.
- **Root cause / current snapshot:** Chỉ Owner/Member. Member thấy tên repo và kênh read-only, không có nhánh Admin. Hệ quả — Thiết kế có thể làm lộ cấu hình quản trị.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Dựng ba fixture role. M chỉ đọc roster và cài đặt riêng, không tải repo/kênh. A quản lý tích hợp và mời MEMBER, không nâng quyền. O có quyền owner. Hạ quyền đóng panel cũ.
- **Verification requirement:** Cao · Playwright một phần (probe, keyboard-search-settings) + source.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-019 · P0 · Quản lý cấu trúc board

- **Module:** board · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** EXTEND
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-BOARD-002, SCR-BOARD-012
- **Related capabilities:** CAP-WORK-008, CAP-DASH-003, CAP-DASH-004, CAP-BOARD-001, CAP-BOARD-002, CAP-BOARD-003
- **Related interactions:** INT-BOARD-003, INT-BOARD-004, INT-BOARD-006, INT-BOARD-007, INT-BOARD-008, INT-BOARD-012, INT-BOARD-014
- **Original finding:** Quản lý cấu trúc board. — Cột đóng sẵn, không có CRUD, reorder hoặc WIP. Hệ quả — Không thể tổ chức quy trình thực tế.
- **Root cause / current snapshot:** Cột đóng sẵn, không có CRUD, reorder hoặc WIP. Hệ quả — Không thể tổ chức quy trình thực tế.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Dựng sửa board, thêm sửa xóa và kéo cột, category và WIP mềm. Vượt ngưỡng cảnh báo vẫn cho di chuyển, lỗi xóa không mất task.
- **Verification requirement:** Cao · Playwright một phần (planning) + source.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-023 · P0 · Xếp hạng và điều hành sprint

- **Module:** gitci · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** EXTEND
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-BOARD-003
- **Related capabilities:** CAP-BOARD-003, CAP-BOARD-005, CAP-BOARD-006, CAP-BOARD-007
- **Related interactions:** INT-BOARD-013, INT-BOARD-015
- **Original finding:** Xếp hạng và điều hành sprint. — Backlog là List, Sprint chỉ biểu diễn khoảng thời gian mẫu. Hệ quả — Mất planning và close sprint.
- **Root cause / current snapshot:** Backlog là List, Sprint chỉ biểu diễn khoảng thời gian mẫu. Hệ quả — Mất planning và close sprint.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Bổ sung route độc lập. Kéo rank, sửa planned, add/remove, start chặn hai active, complete chọn backlog hoặc sprint kế, lịch sử completed và refresh khi conflict.
- **Verification requirement:** Cao · Playwright một phần (extra, planning) + source.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-029 · P0 · Tạo và chỉnh sửa đầy đủ task

- **Module:** gitci · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** EXTEND
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-BOARD-007, SCR-BOARD-008
- **Related capabilities:** CAP-DASH-004, CAP-TASK-001, CAP-TASK-002, CAP-TASK-003, CAP-TASK-004, CAP-TASK-005
- **Related interactions:** INT-BOARD-005, INT-TASK-001, INT-TASK-002, INT-TASK-003, INT-TASK-004, INT-TASK-005, INT-TASK-006, INT-TASK-007
- **Original finding:** Tạo và chỉnh sửa đầy đủ task. — Create chỉ title 100, gán sẵn người/cột/priority. Edit 160 trong khi production 255. Assignee/start chỉ đọc, mô tả mẫu. Hệ quả — Không giao được việc hoặc nhập tiêu đề hợp lệ.
- **Root cause / current snapshot:** Create chỉ title 100, gán sẵn người/cột/priority. Edit 160 trong khi production 255. Assignee/start chỉ đọc, mô tả mẫu. Hệ quả — Không giao được việc hoặc nhập tiêu đề hợp lệ.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Bổ sung chọn cột, gán/tắt gán, priority kể cả URGENT, mô tả Markdown và start/due. Thử tiêu đề 255/256, ngày đảo, giữ draft và confirm bỏ sửa.
- **Verification requirement:** Cao · Playwright một phần (probe, planning) + source.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-030 · P0 · Giữ đúng thứ tự và dữ liệu khi có thay đổi đồng thời

- **Module:** gitci · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** EXTEND
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-BOARD-002, SCR-BOARD-007
- **Related capabilities:** CAP-WORK-008, CAP-DASH-003, CAP-DASH-004, CAP-BOARD-001, CAP-BOARD-002, CAP-BOARD-003
- **Related interactions:** INT-BOARD-004, INT-BOARD-006, INT-BOARD-007, INT-BOARD-008, INT-BOARD-012, INT-BOARD-014, INT-TASK-001, INT-TASK-002
- **Original finding:** Giữ đúng thứ tự và dữ liệu khi có thay đổi đồng thời. — Lọc còn một thẻ vẫn kéo được từ review sang progress. Thiếu khóa khi lọc, tải chưa đủ cột, version, undo và reconcile. Hệ quả — Ghi đè người khác hoặc báo thành công sai.
- **Root cause / current snapshot:** Lọc còn một thẻ vẫn kéo được từ review sang progress. Thiếu khóa khi lọc, tải chưa đủ cột, version, undo và reconcile. Hệ quả — Ghi đè người khác hoặc báo thành công sai.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Khóa kéo khi có filter hoặc cột chưa tải đủ, mở sau clear/load. Mô phỏng If-Match/version cũ, conflict giữ draft, tải lại hoặc bỏ, remote delete khóa lưu. Reconnect nạp snapshot và loại event lặp. Kiểm tra undo move/archive đơn và bulk.
- **Verification requirement:** Cao · Playwright một phần (planning, touch, keyboard-reduced-motion) + source.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-041 · P0 · Phân biệt attribution với trách nhiệm xử lý

- **Module:** workspace · **Lifecycle:** DEFERRED · **Disposition/next action:** DEFER
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-GITCI-001, SCR-GITCI-002
- **Related capabilities:** CAP-GITCI-001, CAP-GITCI-002, CAP-GITCI-003, CAP-FAIL-001, CAP-AI-005, CAP-MCP-001
- **Related interactions:** INT-GITCI-002, INT-GITCI-003, INT-GITCI-004, INT-GITCI-005
- **Original finding:** Git actor và assignee không tạo quyền nhận ca. Không lưu handoff ngoài hợp đồng. — Claim, help, handoff, nhận/từ chối và lịch sử là state local tách assignee. Chưa có owner entity/API. Hệ quả — Hai người có thể tin mình đã nhận cùng lỗi.
- **Root cause / current snapshot:** Claim, help, handoff, nhận/từ chối và lịch sử là state local tách assignee. Chưa có owner entity/API. Hệ quả — Hai người có thể tin mình đã nhận cùng lỗi.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence; prototype: Prototype interaction exists (mock/local state)
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Tách nhãn mô phỏng và ẩn hành động trong bản tích hợp. Nếu duyệt ticket mới, thử hai người nhận đồng thời, giữ owner cũ đến accept, không đổi task assignee.
- **Verification requirement:** Owner decision/OpenSpec before implementation; verification required before closing.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-042 · P0 · Phân biệt bằng chứng provider với mô phỏng run

- **Module:** gitci · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** ALIGN
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-GITCI-001, SCR-GITCI-002
- **Related capabilities:** CAP-GITCI-001, CAP-GITCI-002, CAP-GITCI-003, CAP-FAIL-001, CAP-AI-005, CAP-MCP-001
- **Related interactions:** INT-GITCI-002, INT-GITCI-003, INT-GITCI-004, INT-GITCI-005
- **Original finding:** Chỉ coi run và check do provider xác nhận là bằng chứng. — Log STOMP chi tiết, thời gian và gửi fix/chạy lại/CI đạt do fixture và Demo điều khiển. Hệ quả — Có thể hiểu đã gửi code hoặc đã có bằng chứng thật.
- **Root cause / current snapshot:** Log STOMP chi tiết, thời gian và gửi fix/chạy lại/CI đạt do fixture và Demo điều khiển. Hệ quả — Có thể hiểu đã gửi code hoặc đã có bằng chứng thật.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence; prototype: Prototype interaction exists (mock/local state)
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Gắn nguồn và attempt, giữ demo sandbox riêng. Production chỉ hiển thị check/status/link có thật, không tạo run hay chuyển đạt tại client. Thử pending, log thiếu và webhook muộn.
- **Verification requirement:** Cao · Playwright một phần (morning) + source.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-046 · P0 · Hỏi đáp dự án và breakdown qua chat

- **Module:** ai · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** REUSE
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-AI-001
- **Related capabilities:** CAP-AI-001, CAP-AI-002, CAP-RT-004
- **Related interactions:** INT-AI-001, INT-AI-002, INT-AI-005
- **Original finding:** Hỏi đáp dự án và breakdown qua chat. — Không có overlay ngoài Triage. Hệ quả — Mất entry point AI xuyên ứng dụng.
- **Root cause / current snapshot:** Không có overlay ngoài Triage. Hệ quả — Mất entry point AI xuyên ứng dụng.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Dựng chat theo scope, stream/cancel/retry, Q&A có grounding, proposal chỉnh được. Chỉ create khi đồng ý, từ chối không ghi. Đổi workspace ngắt stream cũ.
- **Verification requirement:** Cao về source · runtime NOT_VERIFIED.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-051 · P0 · Đặt đúng phạm vi số liệu và hàng đợi

- **Module:** workspace · **Lifecycle:** DEFERRED · **Disposition/next action:** DEFER
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-DASH-001
- **Related capabilities:** CAP-DASH-001, CAP-DASH-002, CAP-DASH-003
- **Related interactions:** INT-DASH-001, INT-DASH-002, INT-DASH-003, INT-DASH-005
- **Original finding:** Bộ đếm và drill-down cùng phạm vi, không suy ra lời mời review từ reviewer. — Hôm nay, team feed, PR chờ tôi, CI và tổng sprint dựa trên seed và danh sách gán cứng. Hệ quả — Quyết định sai khi thiếu trang hoặc provider lỗi.
- **Root cause / current snapshot:** Hôm nay, team feed, PR chờ tôi, CI và tổng sprint dựa trên seed và danh sách gán cứng. Hệ quả — Quyết định sai khi thiếu trang hoặc provider lỗi.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence; prototype: Prototype interaction exists (mock/local state)
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Chốt phạm vi board đã tải, công thức và độ mới. Khi thiếu nguồn hiển thị chưa đủ dữ liệu, drill-down khớp tập đếm, không xưng toàn workspace hoặc chờ tôi nếu thiếu căn cứ.
- **Verification requirement:** Owner decision/OpenSpec before implementation; verification required before closing.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-005 · P1 · Xác minh email và khôi phục mật khẩu

- **Module:** auth · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** PRESERVE
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-AUTH-004, SCR-AUTH-005, SCR-AUTH-006
- **Related capabilities:** CAP-AUTH-002, CAP-AUTH-003, CAP-AUTH-006
- **Related interactions:** INT-AUTH-005
- **Original finding:** Xác minh email và khôi phục mật khẩu. — Không có trang xử lý liên kết. Hệ quả — Tài khoản mới hoặc quên mật khẩu bị kẹt.
- **Root cause / current snapshot:** Không có trang xử lý liên kết. Hệ quả — Tài khoản mới hoặc quên mật khẩu bị kẹt.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence; prototype: Prototype interaction exists (mock/local state)
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Dựng link hợp lệ, dùng lại, hết hạn, resend/forgot có Turnstile và cooldown. Reset thành công về login, lỗi giữ form an toàn.
- **Verification requirement:** Cao về source · runtime NOT_VERIFIED.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-006 · P1 · Quản lý hồ sơ và phương thức đăng nhập

- **Module:** auth · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** ALIGN
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-ACCT-001
- **Related capabilities:** CAP-IDENT-001, CAP-IDENT-002, CAP-IDENT-003, CAP-IDENT-004, CAP-IDENT-005, CAP-IDENT-006
- **Related interactions:** INT-ACCT-001, INT-ACCT-002
- **Original finding:** Quản lý hồ sơ và phương thức đăng nhập. — Chỉ có tùy chọn thông báo cá nhân. Hệ quả — Người dùng mất kiểm soát tài khoản.
- **Root cause / current snapshot:** Chỉ có tùy chọn thông báo cá nhân. Hệ quả — Người dùng mất kiểm soát tài khoản.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence; prototype: Prototype interaction exists (mock/local state)
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Thêm lối Account, xem profile, liên kết và ngắt GitHub có reauth, chặn mất phương thức cuối, xóa có xác nhận và xử lý ràng buộc owner.
- **Verification requirement:** Cao · Playwright một phần (probe) + source.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-007 · P1 · Thiết lập MFA và thu hồi phiên

- **Module:** auth · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** ALIGN
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-ACCT-001
- **Related capabilities:** CAP-IDENT-001, CAP-IDENT-002, CAP-IDENT-003, CAP-IDENT-004, CAP-IDENT-005, CAP-IDENT-006
- **Related interactions:** INT-ACCT-001, INT-ACCT-002
- **Original finding:** Thiết lập MFA và thu hồi phiên. — Không có khu bảo mật. Hệ quả — Không thể ứng phó mất thiết bị.
- **Root cause / current snapshot:** Không có khu bảo mật. Hệ quả — Không thể ứng phó mất thiết bị.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence; prototype: Prototype interaction exists (mock/local state)
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Dựng xác minh lại bằng mật khẩu/GitHub, confirm enrollment, thay bộ mã chỉ xem một lần, cursor phiên, revoke phiên hiện tại quay login, phiên khác biến khỏi danh sách.
- **Verification requirement:** Cao về source · runtime NOT_VERIFIED.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-008 · P1 · Quản lý PAT cho MCP

- **Module:** auth · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** PRESERVE
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-ACCT-001
- **Related capabilities:** CAP-IDENT-001, CAP-IDENT-002, CAP-IDENT-003, CAP-IDENT-004, CAP-IDENT-005, CAP-IDENT-006
- **Related interactions:** INT-ACCT-001, INT-ACCT-002
- **Original finding:** Quản lý PAT cho MCP. — Chỉ có copy lệnh truy vấn mẫu. Hệ quả — Không thể thiết lập hoặc ngắt quyền MCP.
- **Root cause / current snapshot:** Chỉ có copy lệnh truy vấn mẫu. Hệ quả — Không thể thiết lập hoặc ngắt quyền MCP.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence; prototype: Prototype interaction exists (mock/local state)
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Dựng create theo tên, copy token và snippet giả một lần, list không lộ bí mật, hủy và xác nhận revoke có lỗi thử lại.
- **Verification requirement:** Cao về source · runtime NOT_VERIFIED.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-012 · P1 · Quản lý đầy đủ vòng đời thành viên

- **Module:** workspace · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** EXTEND
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-WORK-003
- **Related capabilities:** CAP-WORK-003, CAP-WORK-008
- **Related interactions:** INT-WORK-002
- **Original finding:** Quản lý đầy đủ vòng đời thành viên. — 4 người cố định, email chọn sẵn, đổi role và thu hồi cục bộ. Thiếu chuyển chủ và loại người. Hệ quả — Không thể bàn giao an toàn.
- **Root cause / current snapshot:** 4 người cố định, email chọn sẵn, đổi role và thu hồi cục bộ. Thiếu chuyển chủ và loại người. Hệ quả — Không thể bàn giao an toàn.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Bổ sung tìm/phân trang, email và role hợp lệ, duplicate/expired, xác nhận revoke/remove/transfer, bảo toàn một owner và nạp lại quyền.
- **Verification requirement:** Cao · Playwright một phần (settings-actions và confirm) + source.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-013 · P1 · Cấu hình và xóa workspace có kiểm soát

- **Module:** workspace · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** REUSE
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-WORK-004
- **Related capabilities:** CAP-WORK-002, CAP-WORK-008
- **Related interactions:** INT-WORK-003
- **Original finding:** Cấu hình và xóa workspace có kiểm soát. — Bốn tab không có tên và board mặc định hoặc xóa. Hệ quả — Sai điểm vào mặc định, thiếu đường xóa.
- **Root cause / current snapshot:** Bốn tab không có tên và board mặc định hoặc xóa. Hệ quả — Sai điểm vào mặc định, thiếu đường xóa.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Thêm form tên/default board và trạng thái chưa lưu, O nhập đúng tên mới xóa, erasure unavailable ở lại và thử lại, thành công ra picker.
- **Verification requirement:** Cao về source · runtime NOT_VERIFIED.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-014 · P1 · Điều tra và xuất nhật ký

- **Module:** workspace · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** REUSE
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-WORK-005
- **Related capabilities:** CAP-WORK-007, CAP-WORK-008
- **Related interactions:** INT-WORK-006
- **Original finding:** Điều tra và xuất nhật ký. — Không có trang audit. Feed không phải nhật ký bảo mật. Hệ quả — Quản trị mất khả năng truy dấu.
- **Root cause / current snapshot:** Không có trang audit. Feed không phải nhật ký bảo mật. Hệ quả — Quản trị mất khả năng truy dấu.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Dựng phân trang lọc nguồn AUTH/BOARD, action, actor, thời gian. CSV và JSON theo filter, không export page, có busy/limit/403.
- **Verification requirement:** Cao về source · runtime NOT_VERIFIED.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-015 · P1 · Tìm task qua workspace và mở sâu từ mọi trang

- **Module:** workspace · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** EXTEND
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-AI-002, SCR-SHELL-001
- **Related capabilities:** CAP-WORK-009, CAP-SHELL-001, CAP-SHELL-002, CAP-SHELL-003, CAP-SHELL-004, CAP-SEARCH-001
- **Related interactions:** INT-AUTH-006, INT-AUTH-007, INT-SHELL-001, INT-SHELL-003, INT-SEARCH-001, INT-A11Y-001, INT-A11Y-002, INT-A11Y-003
- **Original finding:** Tìm task qua workspace và mở sâu từ mọi trang. — Ctrl K và hash chỉ cho fixture, không mang workspace, board ID và query task thật. Hệ quả — Link từ bên ngoài có thể mở nhầm board.
- **Root cause / current snapshot:** Ctrl K và hash chỉ cho fixture, không mang workspace, board ID và query task thật. Hệ quả — Link từ bên ngoài có thể mở nhầm board.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence; prototype: Prototype interaction exists (mock/local state)
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Giữ /boards/:boardId?task=… và ?workspace=…, map UUID với taskKey, hủy query cũ khi đổi scope. Back giữ lọc và focus, archived/404 có lối về.
- **Verification requirement:** Cao · Playwright một phần (deep-links, touch, morning) + source.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-016 · P1 · Bảo toàn shortcut, theme và ngôn ngữ

- **Module:** shell · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** EXTEND
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-SHELL-001, SCR-BOARD-016
- **Related capabilities:** CAP-WORK-009, CAP-SHELL-001, CAP-SHELL-003, CAP-SHELL-004, CAP-A11Y-001, CAP-I18N-001
- **Related interactions:** INT-AUTH-006, INT-AUTH-007, INT-SHELL-003, INT-SHELL-005, INT-A11Y-001, INT-A11Y-002, INT-A11Y-003
- **Original finding:** Bảo toàn shortcut, theme và ngôn ngữ. — Từ Kanban phím 3 mở Sprint thay Timeline, sau phím 2 không chuyển tiếp bằng 3. Reload từ EN/dark trở lại VI/dark (App.tsx L414). Hệ quả — Phím quen thuộc dẫn sai chức năng.
- **Root cause / current snapshot:** Từ Kanban phím 3 mở Sprint thay Timeline, sau phím 2 không chuyển tiếp bằng 3. Reload từ EN/dark trở lại VI/dark (App.tsx L414). Hệ quả — Phím quen thuộc dẫn sai chức năng.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence; prototype: Prototype interaction exists (mock/local state)
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Đưa 3 về Timeline, 4 Calendar, tách điều hướng Sprint, thử N và / khi IME, kiểm tra giữ locale/theme sau tải lại và chuỗi lỗi dài.
- **Verification requirement:** Cao · Playwright một phần (keyboard-reduced-motion, keyboard-search-settings, reload) + source.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-017 · P1 · Xem việc được giao trên nhiều board

- **Module:** ai · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** EXTEND
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-BOARD-006
- **Related capabilities:** CAP-DASH-002, CAP-SEARCH-001
- **Related interactions:** INT-DASH-004
- **Original finding:** Xem việc được giao trên nhiều board. — Lọc theo initials mẫu, bỏ done, hạn so với ngày cố định. Hệ quả — Bỏ sót việc và đánh giá sai tải.
- **Root cause / current snapshot:** Lọc theo initials mẫu, bỏ done, hạn so với ngày cố định. Hệ quả — Bỏ sót việc và đánh giá sai tải.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence; prototype: Prototype interaction exists (mock/local state)
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Giữ My Tasks có workspace, priority, status, due range, sort, page và link board. Hai board, overdue, done và không được giao cho đúng kết quả.
- **Verification requirement:** Cao · Playwright một phần (probe) + source.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-018 · P1 · Đọc tiến độ và lịch sử board

- **Module:** dashboard · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** EXTEND
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-DASH-001, SCR-BOARD-002
- **Related capabilities:** CAP-WORK-008, CAP-DASH-001, CAP-DASH-002, CAP-DASH-003, CAP-DASH-004, CAP-BOARD-001
- **Related interactions:** INT-DASH-001, INT-DASH-002, INT-DASH-003, INT-DASH-005, INT-BOARD-004, INT-BOARD-006, INT-BOARD-007, INT-BOARD-008
- **Original finding:** Đọc tiến độ và lịch sử board. — Đếm mảng hiện có, feed tĩnh, không có cửa sổ dữ liệu và tải thêm. Hệ quả — Số liệu cục bộ dễ bị hiểu là toàn board.
- **Root cause / current snapshot:** Đếm mảng hiện có, feed tĩnh, không có cửa sổ dữ liệu và tải thêm. Hệ quả — Số liệu cục bộ dễ bị hiểu là toàn board.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence; prototype: Prototype interaction exists (mock/local state)
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Dùng progress theo cửa sổ, activity phân trang, hiện phạm vi và thời điểm, thiếu một nguồn không biến thành 0, drill-down đúng task.
- **Verification requirement:** Cao về source · runtime NOT_VERIFIED.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-020 · P1 · Quản lý vòng đời board

- **Module:** task · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** REUSE
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-BOARD-011
- **Related capabilities:** CAP-BOARD-001
- **Related interactions:** INT-BOARD-002
- **Original finding:** Quản lý vòng đời board. — Không có board archive, restore, delete. Hệ quả — Có thể cho sửa board đã khóa.
- **Root cause / current snapshot:** Không có board archive, restore, delete. Hệ quả — Có thể cho sửa board đã khóa.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Dựng archived read-only, restore chỉ đổi cờ, delete yêu cầu tên chính xác, khi xóa chọn đích còn quyền.
- **Verification requirement:** Cao về source · runtime NOT_VERIFIED.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-021 · P1 · Dùng cùng điều kiện lọc và preset

- **Module:** gitci · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** EXTEND
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-BOARD-002
- **Related capabilities:** CAP-WORK-008, CAP-DASH-003, CAP-DASH-004, CAP-BOARD-001, CAP-BOARD-002, CAP-BOARD-003
- **Related interactions:** INT-BOARD-004, INT-BOARD-006, INT-BOARD-007, INT-BOARD-008, INT-BOARD-012, INT-BOARD-014
- **Original finding:** Dùng cùng điều kiện lọc và preset. — Ô tìm riêng, có sort và ẩn cột nhưng thiếu predicate chung, type và point. Hệ quả — Kết quả khác khi đổi view.
- **Root cause / current snapshot:** Ô tìm riêng, có sort và ẩn cột nhưng thiếu predicate chung, type và point. Hệ quả — Kết quả khác khi đổi view.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Đồng bộ text, assignee, priority, label, due, type, blocked và sort key/title/column/priority/assignee/type/points/due. M preset cá nhân, A thêm/xóa preset board. STOMP giữ sort.
- **Verification requirement:** Cao · Playwright một phần (extra, planning) + source.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-022 · P1 · Preview và thực hiện thao tác hàng loạt

- **Module:** gitci · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** EXTEND
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-BOARD-002, SCR-BOARD-003
- **Related capabilities:** CAP-WORK-008, CAP-DASH-003, CAP-DASH-004, CAP-BOARD-001, CAP-BOARD-002, CAP-BOARD-003
- **Related interactions:** INT-BOARD-004, INT-BOARD-006, INT-BOARD-007, INT-BOARD-008, INT-BOARD-012, INT-BOARD-013, INT-BOARD-014, INT-BOARD-015
- **Original finding:** Preview và thực hiện thao tác hàng loạt. — Chọn dòng và bỏ chọn, không có toolbar thực thi hoặc preview tương đương. Hệ quả — Không thể xử lý danh sách lớn.
- **Root cause / current snapshot:** Chọn dòng và bỏ chọn, không có toolbar thực thi hoặc preview tương đương. Hệ quả — Không thể xử lý danh sách lớn.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Thêm preview, chọn theo trang, move/assign/priority/archive, xác nhận phạm vi, xử lý lỗi từng kết quả và giữ chọn hợp lệ.
- **Verification requirement:** Cao · Playwright một phần (extra) + source.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-024 · P1 · Điều chỉnh lịch theo khoảng ngày

- **Module:** gitci · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** EXTEND
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-BOARD-002, SCR-BOARD-003
- **Related capabilities:** CAP-WORK-008, CAP-DASH-003, CAP-DASH-004, CAP-BOARD-001, CAP-BOARD-002, CAP-BOARD-003
- **Related interactions:** INT-BOARD-004, INT-BOARD-006, INT-BOARD-007, INT-BOARD-008, INT-BOARD-012, INT-BOARD-013, INT-BOARD-014, INT-BOARD-015
- **Original finding:** Điều chỉnh lịch theo khoảng ngày. — Lịch hạn tháng và thanh khoảng sprint, thiếu zoom/editor và mode đầy đủ. Hệ quả — Khó cập nhật lịch ngoài sprint mẫu.
- **Root cause / current snapshot:** Lịch hạn tháng và thanh khoảng sprint, thiếu zoom/editor và mode đầy đủ. Hệ quả — Khó cập nhật lịch ngoài sprint mẫu.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Giữ tháng và danh sách mobile, thêm tuần và điều hướng theo production, zoom Timeline, chỉnh start/due hợp lệ, xử lý overflow ngày và task không hạn.
- **Verification requirement:** Cao · Playwright một phần (planning, sprint-view) + source.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-025 · P1 · Phân tích hiệu suất và tải

- **Module:** gitci · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** REUSE
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-BOARD-004
- **Related capabilities:** CAP-BOARD-008
- **Related interactions:** INT-BOARD-016
- **Original finding:** Phân tích hiệu suất và tải. — Chỉ có đếm sprint và phân công. Hệ quả — Không thể báo cáo theo bộ lọc và ngưỡng.
- **Root cause / current snapshot:** Chỉ có đếm sprint và phân công. Hệ quả — Không thể báo cáo theo bộ lọc và ngưỡng.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Dựng từng chart theo range/sprint, chỉnh ngưỡng task/point, empty và lỗi tải lại giữ bộ lọc.
- **Verification requirement:** Cao · Playwright một phần (probe) + source.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-026 · P1 · Quản trị quy tắc, mẫu và lịch lặp

- **Module:** board · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** REUSE
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-BOARD-005
- **Related capabilities:** CAP-BOARD-009
- **Related interactions:** INT-BOARD-017
- **Original finding:** Quản trị quy tắc, mẫu và lịch lặp. — Không có automation hoặc tạo từ mẫu. Hệ quả — Mất tác vụ lặp và khả năng kiểm tra rule.
- **Root cause / current snapshot:** Không có automation hoặc tạo từ mẫu. Hệ quả — Mất tác vụ lặp và khả năng kiểm tra rule.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Dựng CRUD/toggle rule và execution log, mẫu built-in và custom, recurring cadence bật/tắt. M tạo task từ mẫu nhưng không sửa định nghĩa.
- **Verification requirement:** Cao · Playwright một phần (probe) + source.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-027 · P1 · Dùng custom fields đúng kiểu

- **Module:** board · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** REUSE
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-BOARD-015, SCR-BOARD-007
- **Related capabilities:** CAP-DASH-004, CAP-BOARD-011, CAP-TASK-001, CAP-TASK-002, CAP-TASK-003, CAP-TASK-004
- **Related interactions:** INT-BOARD-011, INT-TASK-001, INT-TASK-002, INT-TASK-004, INT-TASK-005, INT-TASK-006, INT-TASK-007, INT-TASK-008
- **Original finding:** Dùng custom fields đúng kiểu. — Không có định nghĩa hoặc giá trị. Hệ quả — Mất dữ liệu riêng của team.
- **Root cause / current snapshot:** Không có định nghĩa hoặc giá trị. Hệ quả — Mất dữ liệu riêng của team.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Dựng TEXT NUMBER SELECT DATE, A thêm/sửa/xóa field, M cập nhật giá trị, reject sai kiểu và field vừa mất.
- **Verification requirement:** Cao về source · runtime NOT_VERIFIED.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-028 · P1 · Xuất board theo phạm vi

- **Module:** board · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** REUSE
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-BOARD-002
- **Related capabilities:** CAP-WORK-008, CAP-DASH-003, CAP-DASH-004, CAP-BOARD-001, CAP-BOARD-002, CAP-BOARD-003
- **Related interactions:** INT-BOARD-004, INT-BOARD-006, INT-BOARD-007, INT-BOARD-008, INT-BOARD-012, INT-BOARD-014
- **Original finding:** Xuất board theo phạm vi. — Không có export. Hệ quả — Không thể lấy báo cáo ngoại tuyến.
- **Root cause / current snapshot:** Không có export. Hệ quả — Không thể lấy báo cáo ngoại tuyến.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Thêm CSV/PDF, lựa chọn include archived, trạng thái busy, lỗi giới hạn và retry không tải trùng.
- **Verification requirement:** Cao về source · runtime NOT_VERIFIED.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-031 · P1 · Lưu trữ, phục hồi và xóa task

- **Module:** notification · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** REUSE
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-BOARD-013, SCR-BOARD-007
- **Related capabilities:** CAP-DASH-004, CAP-TASK-001, CAP-TASK-002, CAP-TASK-003, CAP-TASK-004, CAP-TASK-005
- **Related interactions:** INT-BOARD-009, INT-TASK-001, INT-TASK-002, INT-TASK-004, INT-TASK-005, INT-TASK-006, INT-TASK-007, INT-TASK-008
- **Original finding:** Lưu trữ, phục hồi và xóa task. — Có thông báo task đã lưu trữ nhưng không thao tác lifecycle. Hệ quả — Không thể dọn hoặc tìm lại task.
- **Root cause / current snapshot:** Có thông báo task đã lưu trữ nhưng không thao tác lifecycle. Hệ quả — Không thể dọn hoặc tìm lại task.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Thêm archive, drawer paging, restore, delete có xác nhận, kiểm tra deep link đã xóa và archive không còn trong active.
- **Verification requirement:** Cao · Playwright một phần (recovery) + source.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-032 · P1 · Quản lý và gán nhiều nhãn

- **Module:** task · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** EXTEND
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-BOARD-014, SCR-BOARD-007
- **Related capabilities:** CAP-DASH-004, CAP-BOARD-010, CAP-TASK-001, CAP-TASK-002, CAP-TASK-003, CAP-TASK-004
- **Related interactions:** INT-BOARD-010, INT-TASK-001, INT-TASK-002, INT-TASK-004, INT-TASK-005, INT-TASK-006, INT-TASK-007, INT-TASK-008
- **Original finding:** Quản lý và gán nhiều nhãn. — Tag fixture lọc được, không quản lý catalog. Hệ quả — Không thể phân loại như hiện tại.
- **Root cause / current snapshot:** Tag fixture lọc được, không quản lý catalog. Hệ quả — Không thể phân loại như hiện tại.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Thêm CRUD tên/màu, attach/detach idempotent, tên trùng hoặc 429 giữ dữ liệu, board archive chặn ghi.
- **Verification requirement:** Cao về source · runtime NOT_VERIFIED.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-033 · P1 · Quản lý loại việc, ước lượng và phụ thuộc

- **Module:** task · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** EXTEND
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-BOARD-007
- **Related capabilities:** CAP-DASH-004, CAP-TASK-001, CAP-TASK-002, CAP-TASK-003, CAP-TASK-004, CAP-TASK-005
- **Related interactions:** INT-TASK-001, INT-TASK-002, INT-TASK-004, INT-TASK-005, INT-TASK-006, INT-TASK-007, INT-TASK-008, INT-TASK-009
- **Original finding:** Quản lý loại việc, ước lượng và phụ thuộc. — Thiếu type, points và đồ thị chặn. Hệ quả — Lập kế hoạch không biết blocker.
- **Root cause / current snapshot:** Thiếu type, points và đồ thị chặn. Hệ quả — Lập kế hoạch không biết blocker.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Hiện issue type, point và blocked count. Thêm/gỡ hai chiều, mở task liên quan, từ chối self/cycle và cập nhật badge.
- **Verification requirement:** Cao về source · runtime NOT_VERIFIED.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-034 · P1 · Bảo toàn vòng đời bình luận và reaction

- **Module:** ai · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** EXTEND
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-BOARD-007
- **Related capabilities:** CAP-DASH-004, CAP-TASK-001, CAP-TASK-002, CAP-TASK-003, CAP-TASK-004, CAP-TASK-005
- **Related interactions:** INT-TASK-001, INT-TASK-002, INT-TASK-004, INT-TASK-005, INT-TASK-006, INT-TASK-007, INT-TASK-008, INT-TASK-009
- **Original finding:** Bảo toàn vòng đời bình luận và reaction. — Có reply và reaction mẫu, giới hạn 1.500 thay vì 5.000 ký tự (L335 và TaskDetailModal L1678), thiếu paging, edit, moderation và mention picker. Hệ quả — Thiếu thông báo đúng đích và kiểm soát nội dung.
- **Root cause / current snapshot:** Có reply và reaction mẫu, giới hạn 1.500 thay vì 5.000 ký tự (L335 và TaskDetailModal L1678), thiếu paging, edit, moderation và mention picker. Hệ quả — Thiếu thông báo đúng đích và kiểm soát nội dung.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Thử 5.000 và 5.001 ký tự, dựng mention theo workspace, phân trang, gửi lỗi giữ draft, tác giả sửa/xóa, A xóa nhưng không sửa của người khác, phản ứng thêm bỏ đúng count, thử edit conflict.
- **Verification requirement:** Cao · Playwright một phần (reply) + source.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-035 · P1 · Checklist thủ công và theo dõi

- **Module:** dashboard · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** EXTEND
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-BOARD-007
- **Related capabilities:** CAP-DASH-004, CAP-TASK-001, CAP-TASK-002, CAP-TASK-003, CAP-TASK-004, CAP-TASK-005
- **Related interactions:** INT-TASK-001, INT-TASK-002, INT-TASK-004, INT-TASK-005, INT-TASK-006, INT-TASK-007, INT-TASK-008, INT-TASK-009
- **Original finding:** Checklist thủ công và theo dõi. — Tick tiêu chí demo hoặc mục AI, thiếu biên tập danh sách và watcher. Hệ quả — Không thể quản lý tiến độ độc lập AI.
- **Root cause / current snapshot:** Tick tiêu chí demo hoặc mục AI, thiếu biên tập danh sách và watcher. Hệ quả — Không thể quản lý tiến độ độc lập AI.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Dựng add/edit/reorder/remove/toggle và badge, thử mục 51, subscribe/unsubscribe chính mình và hiển thị danh sách.
- **Verification requirement:** Cao · Playwright một phần (morning) + source.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-036 · P1 · Quản lý tệp an toàn

- **Module:** task · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** REUSE
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-BOARD-007
- **Related capabilities:** CAP-DASH-004, CAP-TASK-001, CAP-TASK-002, CAP-TASK-003, CAP-TASK-004, CAP-TASK-005
- **Related interactions:** INT-TASK-001, INT-TASK-002, INT-TASK-004, INT-TASK-005, INT-TASK-006, INT-TASK-007, INT-TASK-008, INT-TASK-009
- **Original finding:** Quản lý tệp an toàn. — Không có file panel. Hệ quả — Mất tài liệu gắn task.
- **Root cause / current snapshot:** Không có file panel. Hệ quả — Mất tài liệu gắn task.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Dựng chọn/kéo tệp, quota/type, presign → upload → confirm, retry khi URL hết hạn, preview tải xuống và xác nhận xóa, không giữ URL tạm.
- **Verification requirement:** Cao về source · runtime NOT_VERIFIED.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-037 · P1 · Lịch sử thay đổi và người đang xem

- **Module:** gitci · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** EXTEND
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-BOARD-002, SCR-BOARD-007
- **Related capabilities:** CAP-WORK-008, CAP-DASH-003, CAP-DASH-004, CAP-BOARD-001, CAP-BOARD-002, CAP-BOARD-003
- **Related interactions:** INT-BOARD-004, INT-BOARD-006, INT-BOARD-007, INT-BOARD-008, INT-BOARD-012, INT-BOARD-014, INT-TASK-001, INT-TASK-002
- **Original finding:** Lịch sử thay đổi và người đang xem. — Online cố định, lịch sử CI không phải activity của task. Hệ quả — Dễ hiểu sai ai đang làm việc.
- **Root cause / current snapshot:** Online cố định, lịch sử CI không phải activity của task. Hệ quả — Dễ hiểu sai ai đang làm việc.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Dựng lịch sử theo trang, presence snapshot và event vào/rời, mất kết nối đánh dấu cũ, đổi board bỏ người cũ.
- **Verification requirement:** Cao về source · runtime NOT_VERIFIED.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-038 · P1 · Kết nối kho và bàn giao secret một lần

- **Module:** gitci · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** EXTEND
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-WORK-006
- **Related capabilities:** CAP-WORK-005, CAP-WORK-008, CAP-GITCI-001, CAP-GITCI-004
- **Related interactions:** INT-WORK-004
- **Original finding:** Kết nối kho và bàn giao secret một lần. — Kho/board chọn sẵn, sau connect hoặc rotate chỉ báo trạng thái. Hệ quả — Không hoàn tất cấu hình webhook ở GitHub.
- **Root cause / current snapshot:** Kho/board chọn sẵn, sau connect hoặc rotate chỉ báo trạng thái. Hệ quả — Không hoàn tất cấu hình webhook ở GitHub.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Chọn board cùng workspace, nhập repo hợp lệ, lỗi trùng, show/copy URL và secret giả một lần, xoay có xác nhận và hướng dẫn cập nhật, quay lại không lộ.
- **Verification requirement:** Cao · Playwright một phần (settings-actions (gallery)) + source.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-039 · P1 · Đọc đúng bằng chứng Git và CI theo task

- **Module:** gitci · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** EXTEND
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-BOARD-007, SCR-GITCI-001
- **Related capabilities:** CAP-DASH-004, CAP-TASK-001, CAP-TASK-002, CAP-TASK-003, CAP-TASK-004, CAP-TASK-005
- **Related interactions:** INT-TASK-001, INT-TASK-002, INT-TASK-004, INT-TASK-005, INT-TASK-006, INT-TASK-007, INT-TASK-008, INT-TASK-009
- **Original finding:** Đọc đúng bằng chứng Git và CI theo task. — Vài PR/branch/run cố định, thiếu lịch sử commit, reviewer/check chi tiết theo head và stale. Hệ quả — Chọn nhầm attempt hoặc nhầm trạng thái duyệt.
- **Root cause / current snapshot:** Vài PR/branch/run cố định, thiếu lịch sử commit, reviewer/check chi tiết theo head và stale. Hệ quả — Chọn nhầm attempt hoặc nhầm trạng thái duyệt.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Map task-summaries theo batch, activity và PR page, check theo prId. Thử nhiều PR, head mới, provider down, stale, không liên kết, URL không tin cậy.
- **Verification requirement:** Cao về source · runtime NOT_VERIFIED.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-040 · P1 · Phân cụm lỗi theo repository

- **Module:** workspace · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** REUSE
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-GITCI-003
- **Related capabilities:** CAP-GITCI-003
- **Related interactions:** INT-GITCI-006
- **Original finding:** Phân cụm lỗi theo repository. — Chỉ lọc failed/passed, không có cluster. Hệ quả — Không phát hiện các lỗi lặp.
- **Root cause / current snapshot:** Chỉ lọc failed/passed, không có cluster. Hệ quả — Không phát hiện các lỗi lặp.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Thêm browse theo repository, phân trang, submit failure, hiển thị phương pháp và fallback, chặn sai scope.
- **Verification requirement:** Cao về source · runtime NOT_VERIFIED.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-043 · P1 · Tóm tắt task từ thread và Git

- **Module:** gitci · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** REUSE
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-BOARD-007
- **Related capabilities:** CAP-DASH-004, CAP-TASK-001, CAP-TASK-002, CAP-TASK-003, CAP-TASK-004, CAP-TASK-005
- **Related interactions:** INT-TASK-001, INT-TASK-002, INT-TASK-004, INT-TASK-005, INT-TASK-006, INT-TASK-007, INT-TASK-008, INT-TASK-009
- **Original finding:** Tóm tắt task từ thread và Git. — Chỉ có phân tích CI, không có summary riêng. Hệ quả — Không thể bắt kịp thảo luận dài.
- **Root cause / current snapshot:** Chỉ có phân tích CI, không có summary riêng. Hệ quả — Không thể bắt kịp thảo luận dài.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Dựng generate/retry, no-input, Git thiếu, chỉnh overview và thêm/bỏ mục cục bộ, discard không ghi task.
- **Verification requirement:** Cao về source · runtime NOT_VERIFIED.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-044 · P1 · Đề xuất board và xác nhận lưu

- **Module:** ai · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** REUSE
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-BOARD-010
- **Related capabilities:** CAP-AI-004
- **Related interactions:** INT-AI-004
- **Original finding:** Đề xuất board và xác nhận lưu. — Không có AI draft. Hệ quả — Mất luồng khởi tạo có trợ giúp.
- **Root cause / current snapshot:** Không có AI draft. Hệ quả — Mất luồng khởi tạo có trợ giúp.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Dựng prompt, sửa và bỏ draft, lỗi schema/timeout, chỉ tạo từ draft sau xác nhận và mở board đúng scope.
- **Verification requirement:** Cao về source · runtime NOT_VERIFIED.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-045 · P1 · Suggested fix và checklist đúng attempt

- **Module:** gitci · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** EXTEND
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-GITCI-002, SCR-BOARD-007
- **Related capabilities:** CAP-DASH-004, CAP-TASK-001, CAP-TASK-002, CAP-TASK-003, CAP-TASK-004, CAP-TASK-005
- **Related interactions:** INT-TASK-001, INT-TASK-002, INT-TASK-004, INT-TASK-005, INT-TASK-006, INT-TASK-007, INT-TASK-008, INT-TASK-009
- **Original finding:** Suggested fix và checklist đúng attempt. — Có timeout, diff và chọn item. Dữ liệu gắn incident mẫu, chưa phân biệt summary unavailable/expired, lỗi ghi từng mục. Hệ quả — Áp dụng nhầm hoặc thêm trùng checklist.
- **Root cause / current snapshot:** Có timeout, diff và chọn item. Dữ liệu gắn incident mẫu, chưa phân biệt summary unavailable/expired, lỗi ghi từng mục. Hệ quả — Áp dụng nhầm hoặc thêm trùng checklist.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Chọn task/attempt, hiển thị missing/denied/expired và retry theo code, diff null không tạo diff, copy Markdown/MCP theo UUID, checklist đề xuất độc lập và xác nhận ghi từng item, retry chỉ mục lỗi.
- **Verification requirement:** Cao · Playwright một phần (morning) + source.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-047 · P1 · Đồng bộ inbox của chính user

- **Module:** dashboard · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** EXTEND
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-NOTIF-001, SCR-NOTIF-002
- **Related capabilities:** CAP-NOTIF-001, CAP-NOTIF-002, CAP-RT-003
- **Related interactions:** INT-SHELL-002, INT-NOTIF-001, INT-NOTIF-002, INT-NOTIF-003, INT-NOTIF-004, INT-NOTIF-005
- **Original finding:** Đồng bộ inbox của chính user. — Badge đọc được, search local, không có tải thêm và reconcile hàng đợi thật. Hệ quả — Có thể mất hoặc đếm đôi thông báo.
- **Root cause / current snapshot:** Badge đọc được, search local, không có tải thêm và reconcile hàng đợi thật. Hệ quả — Có thể mất hoặc đếm đôi thông báo.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence; prototype: Prototype interaction exists (mock/local state)
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Dựng load more, retry mark lỗi, unread authoritative, reconnect không trùng eventId. Link referenceId cũ/khác workspace có fallback an toàn.
- **Verification requirement:** Cao · Playwright một phần (morning, recovery) + source.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-048 · P1 · Chỉ cung cấp hành động lưu được

- **Module:** ai · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** ALIGN
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-NOTIF-002, SCR-GITCI-002
- **Related capabilities:** CAP-GITCI-002, CAP-FAIL-001, CAP-AI-005, CAP-MCP-001, CAP-NOTIF-001, CAP-NOTIF-002
- **Related interactions:** INT-GITCI-002, INT-GITCI-004, INT-GITCI-005, INT-NOTIF-002, INT-NOTIF-003, INT-NOTIF-004, INT-NOTIF-005
- **Original finding:** Server hỗ trợ chuyển sang đã đọc, chưa có chiều ngược hoặc thông báo checklist tương ứng. — Đánh dấu chưa đọc đảo cờ local, thêm checklist sinh notice mẫu. Không thấy write unread hoặc event chuyên biệt. Hệ quả — Reload làm mất trạng thái đã hứa.
- **Root cause / current snapshot:** Đánh dấu chưa đọc đảo cờ local, thêm checklist sinh notice mẫu. Không thấy write unread hoặc event chuyên biệt. Hệ quả — Reload làm mất trạng thái đã hứa.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence; prototype: Prototype interaction exists (mock/local state)
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Bỏ hoặc ghi rõ local, không tự tăng server count. Nếu cần persistence, chốt semantics và test đa thiết bị trước khi mở.
- **Verification requirement:** Cao · Playwright một phần (inbox-actions (gallery), morning) + source.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-049 · P1 · Điều khiển kênh và phạm vi mute

- **Module:** gitci · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** EXTEND
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-NOTIF-003, SCR-NOTIF-002
- **Related capabilities:** CAP-NOTIF-001, CAP-NOTIF-002, CAP-NOTIF-003, CAP-RT-003
- **Related interactions:** INT-ACCT-005, INT-NOTIF-002, INT-NOTIF-003, INT-NOTIF-004, INT-NOTIF-005, INT-NOTIF-006
- **Original finding:** Điều khiển kênh và phạm vi mute. — Có năm nhóm, giờ và preview mẫu, mute tại inbox. Thiếu board/task menu đúng chỗ, version và lỗi lịch. Hệ quả — Dễ ghi đè tùy chọn hoặc hiểu sai suppression.
- **Root cause / current snapshot:** Có năm nhóm, giờ và preview mẫu, mute tại inbox. Thiếu board/task menu đúng chỗ, version và lỗi lịch. Hệ quả — Dễ ghi đè tùy chọn hoặc hiểu sai suppression.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence; prototype: Prototype interaction exists (mock/local state)
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Dựng menu board và task, test mute/unmute, zone sai, preview rỗng, version cũ yêu cầu reload, lưu không làm mất trường push/DND từ M-003.
- **Verification requirement:** Cao · Playwright một phần (keyboard-search-settings, inbox-actions) + source.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-050 · P1 · Quản lý đích và loại sự kiện

- **Module:** gitci · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** EXTEND
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-WORK-007
- **Related capabilities:** CAP-WORK-006, CAP-WORK-008, CAP-NOTIF-004
- **Related interactions:** INT-WORK-005, INT-NOTIF-007
- **Original finding:** Quản lý đích và loại sự kiện. — Ba kênh sẵn chỉ CI, bật/tắt và test giả. Thiếu CRUD, URL, event khác. Hệ quả — Không cấu hình được cảnh báo thật.
- **Root cause / current snapshot:** Ba kênh sẵn chỉ CI, bật/tắt và test giả. Thiếu CRUD, URL, event khác. Hệ quả — Không cấu hình được cảnh báo thật.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Thêm label, provider, URL mask và thay URL, chọn CI_FAILURE/PR_OPENED/PR_MERGED/DEADLINE_RISK, disable và delete confirm. Test lỗi không lộ URL, thử lại đúng đích.
- **Verification requirement:** Cao · Playwright một phần (settings-actions, recovery) + source.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-054 · P1 · Khôi phục lỗi và trạng thái chờ nhất quán

- **Module:** shell · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** EXTEND
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-SHELL-003
- **Related capabilities:** CAP-AUTH-006, CAP-SHELL-002, CAP-SHELL-005
- **Related interactions:** INT-SHELL-006, INT-A11Y-004
- **Original finding:** Khôi phục lỗi và trạng thái chờ nhất quán. — Có fallback lazy, timeout và offline cục bộ. Thiếu model lỗi permission, 429 và stale xuyên màn. Hệ quả — Lặp request hoặc mất draft khi dịch vụ lỗi.
- **Root cause / current snapshot:** Có fallback lazy, timeout và offline cục bộ. Thiếu model lỗi permission, 429 và stale xuyên màn. Hệ quả — Lặp request hoặc mất draft khi dịch vụ lỗi.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence; prototype: Prototype interaction exists (mock/local state)
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Dùng token đã duyệt cho busy, empty, fieldErrors, 403/404/409/429/503. Thử Retry-After, retry không ghi hai lần, focus về lỗi và giữ dữ liệu cũ có nhãn.
- **Verification requirement:** Cao về source · runtime NOT_VERIFIED.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-052 · P2 · Chốt phạm vi lưu tuỳ biến

- **Module:** workspace · **Lifecycle:** DEFERRED · **Disposition/next action:** DEFER
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-DASH-001
- **Related capabilities:** CAP-DASH-001, CAP-DASH-002, CAP-DASH-003
- **Related interactions:** INT-DASH-001, INT-DASH-002, INT-DASH-003, INT-DASH-005
- **Original finding:** Phân tách lựa chọn trình bày khỏi vai và quyết định review. — Ghim, PR đã xem, persona và widget lưu cục bộ. Hệ quả — Có thể bị hiểu là approval GitHub hoặc quyền quản trị.
- **Root cause / current snapshot:** Ghim, PR đã xem, persona và widget lưu cục bộ. Hệ quả — Có thể bị hiểu là approval GitHub hoặc quyền quản trị.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence; prototype: Prototype interaction exists (mock/local state)
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Ghi rõ trạng thái cục bộ, tách seen khỏi decision provider. Đổi persona không đổi quyền, đổi account reset tùy chọn.
- **Verification requirement:** Owner decision/OpenSpec before implementation; verification required before closing.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-053 · P2 · Đóng kiểm tra accessibility còn mở

- **Module:** shell · **Lifecycle:** PARTIALLY_RESOLVED · **Disposition/next action:** EXTEND
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-BOARD-002, SCR-BOARD-007
- **Related capabilities:** CAP-WORK-008, CAP-DASH-003, CAP-DASH-004, CAP-BOARD-001, CAP-BOARD-002, CAP-BOARD-003
- **Related interactions:** INT-BOARD-004, INT-BOARD-006, INT-BOARD-007, INT-BOARD-008, INT-BOARD-012, INT-BOARD-014, INT-TASK-001, INT-TASK-002
- **Original finding:** Đóng kiểm tra accessibility còn mở. — 6 checkbox 16×16 ở List, 52 lượt axe cần kiểm tra tay. Chưa kết luận vi phạm. Hệ quả — Nguy cơ khó chạm hoặc focus bị che.
- **Root cause / current snapshot:** 6 checkbox 16×16 ở List, 52 lượt axe cần kiểm tra tay. Chưa kết luận vi phạm. Hệ quả — Nguy cơ khó chạm hoặc focus bị che.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Đo hit area và khoảng cách, kiểm tra contrast thực và aria-hidden-focus theo từng state. Test Tab ngược, zoom 200%, tooltip, screen reader và reduced motion trên dialog/menu.
- **Verification requirement:** Cao · Playwright một phần (matrix, extra) + source.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-055 · P2 · Tách regression legacy khỏi product

- **Module:** gitci · **Lifecycle:** DEFERRED · **Disposition/next action:** DEFER
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-ALT-002
- **Related capabilities:** —
- **Related interactions:** —
- **Original finding:** Tách regression legacy khỏi product. — Ba script vẫn đỏ ở hai lượt. Một lần đổi role timeout rồi xanh. Hệ quả — Không có gate hồi quy ổn định.
- **Root cause / current snapshot:** Ba script vẫn đỏ ở hai lượt. Một lần đổi role timeout rồi xanh. Hệ quả — Không có gate hồi quy ổn định.
- **Existing reusable implementation:** —
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Đối chiếu route/heading, locale và hình học với quyết định đã duyệt trước khi sửa test hoặc UI. Chạy 3 lượt cô lập và lưu kết quả từng script.
- **Verification requirement:** Owner decision/OpenSpec before implementation; verification required before closing.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-056 · P3 · Quyết định đưa API M-003 lên web

- **Module:** auth · **Lifecycle:** DEFERRED · **Disposition/next action:** DEFER
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-ACCT-001
- **Related capabilities:** CAP-IDENT-001, CAP-IDENT-002, CAP-IDENT-003, CAP-IDENT-004, CAP-IDENT-005, CAP-IDENT-006
- **Related interactions:** INT-ACCT-001, INT-ACCT-002
- **Original finding:** Quyết định đưa API M-003 lên web. — Có PATCH me, change-password, revokeOthers và preview phía API, thiếu điều khiển tương ứng trên SPA cho ba thao tác đầu. Hệ quả — Không phân biệt parity với mở rộng web.
- **Root cause / current snapshot:** Có PATCH me, change-password, revokeOthers và preview phía API, thiếu điều khiển tương ứng trên SPA cho ba thao tác đầu. Hệ quả — Không phân biệt parity với mở rộng web.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence; prototype: Prototype interaction exists (mock/local state)
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Chốt web hay mobile cho từng thao tác. Nếu chọn web, test reauth và không thay đổi phiên ngoài mục tiêu. Preview xem ở luồng mời.
- **Verification requirement:** Owner decision/OpenSpec before implementation; verification required before closing.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-057 · P3 · Chọn phạm vi mobile và inbox mở rộng

- **Module:** workspace · **Lifecycle:** DEFERRED · **Disposition/next action:** DEFER
- **Finding scope:** Full DevFlow product parity/migration gap (pre-batch-1 snapshot)
- **Related screens:** SCR-NOTIF-002, SCR-NOTIF-003
- **Related capabilities:** CAP-NOTIF-001, CAP-NOTIF-002, CAP-NOTIF-003, CAP-RT-003
- **Related interactions:** INT-ACCT-005, INT-NOTIF-002, INT-NOTIF-003, INT-NOTIF-004, INT-NOTIF-005, INT-NOTIF-006
- **Original finding:** Chọn phạm vi mobile và inbox mở rộng. — Thiếu quản lý device, quiet hours/snooze, workspace mute/list và xóa notice trên SPA hiện tại. Hệ quả — Nguy cơ nhầm API mobile thành yêu cầu cho web.
- **Root cause / current snapshot:** Thiếu quản lý device, quiet hours/snooze, workspace mute/list và xóa notice trên SPA hiện tại. Hệ quả — Nguy cơ nhầm API mobile thành yêu cầu cho web.
- **Existing reusable implementation:** production: See related capabilities productionFrontend/backend evidence; prototype: Prototype interaction exists (mock/local state)
- **Priority note:** Priority preserved from GAP register; not a new requirement.
- **Dependencies:** —
- **Acceptance criteria:** Đối chiếu Expo và nhu cầu web. Nếu mở web, test mask device, qua nửa đêm, bypass, scope mute và delete của chính user.
- **Verification requirement:** Owner decision/OpenSpec before implementation; verification required before closing.
- **Current evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### GAP-059 · P1 · Design drift: prototype auth illustration responsive behavior

- **Module:** auth · **Lifecycle:** OPEN · **Disposition/next action:** ALIGN
- **Finding scope:** Registry-discovered design drift (see DEC-017)
- **Related screens:** SCR-AUTH-001, SCR-AUTH-002
- **Related capabilities:** CAP-AUTH-001
- **Related interactions:** INT-AUTH-001, INT-AUTH-004
- **Original finding:** Production AuthLayout illustrated shows a shallow h-28 BranchIllustration strip on mobile and side panel from md; prototype AuthCard hides the illustration below 55rem. Audit 11 records the responsive adjustment as prototype-only and not pixel-confirmed against AuthLayout.
- **Root cause / current snapshot:** Prototype auth layout implemented as a centered card with illustration hidden below breakpoint instead of production full-page split with mobile strip.
- **Existing reusable implementation:** production: AuthLayout.jsx with BranchIllustration responsive strip; prototype: AuthCard branch illustration desktop
- **Priority note:** Design drift to review before auth migration.
- **Dependencies:** DEC-017
- **Acceptance criteria:** Owner confirms intended responsive auth illustration (mobile strip vs hidden); prototype or production layout aligned accordingly and verified at 360/390/768/1440 VI/EN light/dark.
- **Verification requirement:** Owner review + visual runtime verification.
- **Current evidence:** develop:frontend/src/components/auth/AuthLayout.tsx, worktree:docs/component-gallery/src/product/auth/controls.tsx, worktree:docs/component-gallery/audit/11-BATCH_1_5_REVIEW.md

### GAP-060 · P1 · Design/behavior drift: prototype task title and comment length limits

- **Module:** task · **Lifecycle:** OPEN · **Disposition/next action:** ALIGN
- **Finding scope:** Registry-discovered design/behavior drift (see DEC-023)
- **Related screens:** SCR-BOARD-007
- **Related capabilities:** CAP-TASK-001, CAP-TASK-003
- **Related interactions:** INT-TASK-002, INT-TASK-004
- **Original finding:** Prototype TaskDetail title input maxLength=160 and comment textarea maxLength=1500; production TASK_TITLE_MAX_LENGTH=255 code points and TaskDetailModal comment maxLength=5000 (backend TaskManagementService.MAX_TITLE_CODE_POINTS=255). New task quick-create in prototype already validates 255 code points.
- **Root cause / current snapshot:** Prototype detail form limits were not updated to production validation constants.
- **Existing reusable implementation:** production: boardValidation.ts constants and TaskDetailModal maxLength; prototype: Board quick-create 255 code points validation
- **Priority note:** Design/behavior drift; owner review before editing UI.
- **Dependencies:** DEC-023
- **Acceptance criteria:** Owner confirms production limits 255 code points/5000 comment; prototype detail aligned (or documented deliberate difference) and tested with Unicode/emoji boundaries.
- **Verification requirement:** Owner review + runtime verification of length validation.
- **Current evidence:** worktree:docs/component-gallery/src/sections/TaskDetail.tsx, develop:frontend/src/board/boardValidation.ts, develop:frontend/src/components/board/TaskDetailModal.tsx, develop:backend/board-impl/src/main/java/io/devflow/board/internal/TaskManagementService.java


## Restricted demo T-085 (separate gate)

### GAP-058 · P0 · Khóa route theo release profile (restricted demo T-085)

- **Lifecycle:** DEFERRED · **Next action:** DEFER
- **Scope:** Restricted T-085 demo release profile (separate from full-product parity)
- **Original finding:** Chỉ route cho phép được sử dụng, có bằng chứng ở hai biên và hai client. Không có profile gateway/service, demo còn mời, đổi role, rotate và gọi AI mẫu. **Hệ quả** — Có thể trình diễn sai quyền hoặc nhầm fixture thành chứng cứ.
- **Root cause:** Five-service split/restricted profile is planned only (0/47 tasks); prototype demo controls do not enforce gateway/service policy.
- **Dependencies:** openspec/changes/t-085-five-service-migration, Expo app from Xuan Le
- **Acceptance criteria:** Restricted route matrix enforced at gateway/services, prebound synthetic identities, signed Git/CI -> AI summary -> one inbox notification verified on web and Expo, recovery/rollback evidence, owner sign-off.
- **Verification requirement:** Live stack/profile verification; required before T-085 GO.
- **Evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md, develop:openspec/changes/t-085-five-service-migration/proposal.md, develop:openspec/changes/t-085-five-service-migration/design.md, worktree:docs/component-gallery/audit/08-DESIGN_FREEZE_CHECKLIST.md

