# P0 — Smoke E2E trên stack microservices

Thiết kế: [E2E_FULL_TEST_DESIGN](../reviews/E2E_FULL_TEST_DESIGN_2026-12-31_VI.md). Chạy sau mỗi lần dựng stack. Lượt `P0-20270101-0057` trên cổng 8444 đã qua 11/11 ca chức năng. Xem [kết quả đối chiếu](../reviews/E2E_SETUP_RECHECK_2026-12-31_VI.md#chạy-p0-ngày-01012027).

## Quy ước

- Origin: `https://devflow.localhost:<cổng>`. Hai phiên tách biệt: **A** = `owner`, **B** = `member`.
- Dữ liệu mỗi lần chạy mang mã `P0-<yyyymmdd-hhmm>` (gọi là `RUN`).
- Thao tác qua UI. API và database chỉ để xác nhận.
- Kết quả: PASS, FAIL, BLOCKED, NOT RUN. Một ca FAIL ở P0-00..02 thì dừng.
- Không ghi mật khẩu, token, link mail vào báo cáo hay ảnh chụp.

## Chuẩn bị

Chạy từ checkout tin cậy. Xem [devflow-qa](../../.agents/skills/devflow-qa/SKILL.md) trước khi dựng mới. Chỉ dùng stack của phiên mình. Không chạy `up`, `stop` hay reset trên stack đang được người khác dùng.

```bash
# Chỉ khi được phép dựng mới, mặc định dùng Mailpit
# python3 scripts/qa/e2e_stack.py up --mail local
python3 scripts/qa/e2e_stack.py check
```

Dừng nếu chưa có `READY`. Dùng đúng URL đã phát hiện. Ví dụ khi web ở 8444, `DEVFLOW_EDGE_PORT=8444` là tùy chọn cho cả `check` và lệnh tài khoản. Tạo người dùng lần đầu hoặc dùng lại cùng nhãn.

```bash
python3 scripts/qa/e2e_account.py owner
python3 scripts/qa/e2e_account.py member
```

Tài khoản lưu riêng tại `~/.local/state/devflow-e2e/accounts/`. Tối đa 3 đăng ký mỗi IP trong 10 phút. Chạy lại sau gián đoạn với cùng nhãn. Chỉ dùng `--check-ai` nếu cần kiểm tra riêng board draft. Mặc định đọc Mailpit trên cổng inbox đã phát hiện. Nếu stack dùng Brevo, phải được phép gửi trước và thêm `--mail real` khi đăng ký. Mọi người dùng và người nhận lời mời phải là địa chỉ thêm dấu cộng của `TEST_EMAIL_ADDRESS`. Không gửi Discord thật khi chưa được phép.

## Ca kiểm thử

| ID | Bước | Mong đợi trên UI | Xác nhận thêm | Ngưỡng |
|---|---|---|---|---|
| P0-00 | `e2e_stack.py check` | `READY` đúng origin | Đúng source, fingerprint, cổng, subnet, health, cấu hình mail và danh sách model từ host. Chưa xác nhận inference hay giao thư | Bắt buộc |
| P0-01 | A: đăng nhập sai mật khẩu, rồi đúng | Lỗi không cho biết email có tồn tại; sau đó vào `/workspaces`, reload vẫn đăng nhập | | LCP ≤ 2,5 s |
| P0-02 | A tạo workspace `RUN` | Vào workspace mới | Trong DB `devflow_auth`, lọc `workspaces` bằng `WHERE name = :RUN` và kiểm tra ID vừa tạo, đúng một dòng, A là chủ | ghi ≤ 1 s |
| P0-03 | B đăng nhập trước. A mở `/workspaces/:id/members`, mời B. B mở link trong Mailpit hoặc hộp thư test đã duyệt, chọn “Chấp nhận lời mời” | Nếu hết phiên, B đăng nhập để chấp nhận. B thấy `RUN`, A reload danh sách rồi thấy B | `workspace_members` có B trong workspace đó | mail ≤ 60 s (ghi nhận) |
| P0-04 | A chọn “Tạo board mới”, nhập `RUN`, chọn Kanban chuẩn và bấm “Tạo board” | Board mở với 4 cột | 1 POST board rồi 4 POST cột tuần tự. DB `devflow_board` có 4 dòng trong `columns WHERE board_id = :board_id` | ≤ 1 s mỗi POST, ghi riêng tổng |
| P0-05 | B mở sẵn board. A: tạo task `RUN task`, gán cho B | Thẻ hiện ở A; hiện ở B **không reload** | `tasks`, `task_assignees` | realtime ≤ 2 s |
| P0-06 | B mở chuông, bấm một lần vào thông báo mới | Đúng một thông báo giao task. Cùng lần bấm mở đúng task và đánh dấu đã đọc, badge giảm, reload vẫn đúng | Lọc `devflow_notification.notifications` theo B, loại và task của RUN, đúng một dòng đã đọc | ≤ 5 s tới khi hiện |
| P0-07 | B: kéo thẻ sang cột kế tiếp | A thấy thẻ đổi cột; reload cả hai vẫn đúng | `tasks.column_id` | realtime ≤ 2 s |
| P0-08 | A hỏi chat “Task `RUN task` đang ở trạng thái nào và ai phụ trách?” | Đúng `IN_PROGRESS` sau P0-07 và đúng B. Không có chú thích “Trả lời ngoại tuyến, không dùng mô hình AI.” | Có các frame nội dung và END thành công, không có `metadata.offline=true`, không có lỗi AI. Đối chiếu trạng thái thay vì tên cột | Hoàn tất ≤ 20 s, chỉ ghi nhận thời gian hiện chữ đầu |
| P0-09 | Phiên chưa đăng nhập mở URL board; gọi `GET /api/v1/boards/{id}` không token | Chuyển về `/login` rồi quay lại đúng board sau đăng nhập; API trả 401, không có stack trace | | |
| P0-10 | So sánh với mốc đầu RUN, chỉ ghi bằng chứng đã lọc | Không có ERROR, 5xx hoặc sự kiện mắc kẹt mới chưa giải thích được | Kiểm tra log web, gateway, 5 service, postgres, rabbitmq, redis, minio và mailpit. So sánh `split_transport_quarantine` và `split_transport_parked` trước/sau ở đúng 4 DB devflow_board, devflow_gitci, devflow_ai, devflow_notification. Auth không có hai bảng này | Không yêu cầu xóa lịch sử |

## Đo và kết luận

Sai kết quả chức năng, phân quyền, dữ liệu hoặc AI ngoại tuyến là FAIL. P0-08 quá 20 s từ gửi đến END cũng FAIL. Các mốc khác chỉ ghi nhận trong một lượt P0. Thiếu công cụ thì ghi “chưa đo”, không suy ra p95. Dùng quy trình [G18](../reviews/E2E_FULL_TEST_DESIGN_2026-12-31_VI.md#g18--hiệu-năng-người-dùng-cảm-nhận). Tính thời gian mail từ phản hồi mời thành công tới lúc thư xuất hiện, ghi cả chu kỳ polling. Quét log cục bộ theo thời điểm bắt đầu, không chép payload hay URL có token vào báo cáo.

## Giao diện, ghi kèm khi chạy

- Ảnh chụp: `/workspaces`, Kanban, task modal, chuông, chat.
- Ghi lại: trạng thái đang tải khi tạo board và khi AI trả lời, bấm đúp nút tạo không sinh bản trùng, console trình duyệt không có lỗi.

## Báo cáo

`~/.local/state/devflow-e2e/runs/<RUN>/report.md`: commit, cổng, bảng kết quả, số đo thời gian, lỗi (bước, mong đợi, thực tế, bằng chứng), việc chưa chạy.

## Không thuộc P0

GitHub OAuth, Git/CI, email thông báo, Discord. Các phần này nằm ở P1 vì phụ thuộc bên thứ ba.
