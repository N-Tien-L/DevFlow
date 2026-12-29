# Frontend Wireframe Preview

Bản preview layout/component của toàn bộ frontend DevFlow, dùng để review giao diện trước khi
polish UI/UX. Mỗi khung có 2 phần: **wireframe** (vẽ bằng CSS, mô tả cấu trúc + label thật) và
**ảnh thật** chụp từ app đang chạy.

## Xem trang

```bash
cd docs/wireframes/devflow-wireframe-preview
python3 -m http.server 4173 --bind 127.0.0.1
# mở http://127.0.0.1:4173/
```

## Nội dung hiện tại (2026-12-15)

**41 khung · 9 nhóm · 39 màn hình thật + 2 khung planned**

| Nhóm | Số khung | Nội dung |
|---|---|---|
| Auth & Onboarding | 7 | Login, Register (2 màn), Verify email (5 state), Forgot password (2 màn), Reset password (5 state), Invitation accept (5 state), GitHub callback |
| Workspace, Account & Git | 5 | Workspace selection, Workspace create, **Workspace members**, **Repository connections**, Account (4 section gồm PAT + notification preferences) |
| Board — 4 chế độ xem | 6 | Empty workspace, Empty board, Kanban, **Danh sách**, **Timeline**, **Lịch** |
| Board · Trang con | 3 | **Backlog & Sprint**, **Báo cáo nâng cao**, **Tự động hóa** |
| Công việc của tôi | 1 | **MyTasksPage** |
| Modals & Drawers | 11 | Create board, Board settings, Column, Create task, Task detail (2 tab), Labels, Custom fields, Archived drawer, Export menu, ChatPanel |
| Overlay toàn cục | 3 | Global search (Ctrl K), Notification dropdown, Account menu |
| Trạng thái & biến thể | 3 | Offline/mất đồng bộ, 4 biến thể cột trống, Dark mode |
| Chưa có UI · Planned | 2 | AI Risk & CI Triage Center, T-077 (chưa merge) |

Ba chế độ xem trên thanh công cụ:

- **Tổng quan** — lưới tất cả khung, kèm group header.
- **Chi tiết từng trang** — frame lớn một khung, điều hướng prev/next bằng phím mũi tên.
- **Bản thật (Real)** — bật/tắt ảnh screenshot thật dưới mỗi wireframe.
- **Highlight AI & điểm trống AI** — tô sáng phần AI và các khoảng trống chưa thiết kế.

## Thư mục

```
docs/wireframes/
├── README.md                        # file này
├── GAP-ANALYSIS.md                  # phân tích khác biệt preview ↔ code, checklist dựng lại
└── devflow-wireframe-preview/
    ├── index.html                   # trang preview (HTML tĩnh tự chứa)
    ├── shots/                       # ảnh của bản preview cũ (2026-11)
    └── shots-v2/                    # 40 ảnh JPEG chụp lại 2026-12-15 (bản đang dùng)
```

## Ghi chú

Đây là tài liệu thiết kế tham chiếu, không phải code chạy trong app. Nguồn sự thật cho hành vi vẫn
là `docs/PRODUCT_SPEC.md` cùng `openspec/specs/`. Khi UI thật lệch khỏi wireframe, cập nhật ảnh
trong `shots-v2/` thay vì để tài liệu mục dần.

## Lịch sử

- **2026-11** — bản đầu: 21 khung (18 thật + 3 MISSING), chụp trước khi board mở rộng.
- **2026-12-15** — dựng lại: 41 khung, thêm 7 route còn thiếu, 4 board view mode, 3 trang con,
  PAT UI và Workspace Members (trước đó vẽ sai là MISSING), dark mode, 2 khung planned.
  Kèm 3 bug layout đã fix trong `BoardPage.tsx` và `BoardExportMenu.tsx`.
