# Biên bản Smoke Test — DevFlow (mẫu)

> **Mã báo cáo:** SMOKE-YYYY-MM-DD-NN
> **Ngày chạy:** YYYY-MM-DD, HH:MM–HH:MM (GMT+7)
> **Môi trường:** local Compose / staging / production
> **Người thực hiện:**
> **Người phê duyệt:**
> **Kết luận nhanh:** PASS / FAIL / PASS có điều kiện

---

## 1. Phạm vi

- Trong phạm vi: ...
- Ngoài phạm vi: ...

## 2. Môi trường

| Thành phần | Giá trị |
|---|---|
| Commit | |
| Image backend/frontend | |
| Runtime (JDK/Node) | |
| Database + Flyway | |
| Feature flags | |

## 3. Kết quả tổng hợp

| Hạng mục | Kết quả | Thời gian |
|---|---|---|
| G0 backend | | |
| G0 frontend | | |
| G0 OpenSpec | | |
| L1 smoke | | |
| L3 post-deploy | | |
| Cleanup | | |

## 4. Chi tiết theo cổng

- G1 hạ tầng/edge:
- G2–G4 auth/reset:
- G5 workspace/RBAC:
- G6 board/task:
- G7 notification:
- G8 AI:
- G9 Git/CI:
- G10–G11 PAT/MCP/realtime:
- G12 security/GDPR:
- L2 UI (nếu chạy):
- L3 production:

## 5. Bằng chứng

- Log L1: `evidence/...log`
- Log L3:
- Ảnh Grafana:
- CI run URL:
- Screenshot UI:

## 6. Sai lệch / lỗi phát hiện

| Mô tả | Mức độ | Xử lý | Ticket |
|---|---|---|---|
| | | | |

## 7. Chưa kiểm chứng / rủi ro còn lại

1.
2.

## 8. Kết luận và rollback

- GO/NO-GO:
- Điều kiện còn lại:
- Tiêu chí rollback:

## 9. Ký xác nhận

| Vai trò | Tên | Kết quả | Thời điểm |
|---|---|---|---|
| Deployer | | ☐ Pass | |
| Reviewer | | ☐ Pass | |
| On-call 30' | | ☐ Ổn định | |