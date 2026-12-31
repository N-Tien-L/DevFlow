# Đối chiếu 19 phát hiện về setup E2E

Nhánh `chore/e2e-split-stack`, HEAD `9924b196`, gồm cả tệp chưa commit. Đối chiếu báo cáo đầu vào `E2E_SETUP_INDEPENDENT_REVIEW_2026-12-31_VI.md` với mã trước sửa. Các dòng dưới đây trỏ tới bản sau sửa trừ nơi ghi rõ “cũ”. Hai runner và test E2E chưa được Git theo dõi lúc bắt đầu.

## Chặn

| Mục | Kết luận và bằng chứng |
|---|---|
| C-01 | Đúng. `scripts/qa/e2e_stack.py:171` cũ dùng 8443 khi thiếu biến. Docker thực tế bind 8444. Dòng 176–240 và 338–358 hiện lấy mapping đúng project, chặn khi truyền sai cổng. |
| C-02 | Đúng về đường dẫn. `scripts/qa/README.md:3–7` cũ đã nhắc runner nhưng vẫn dẫn tới LIVE. `scripts/qa/browser.cjs:8` cố định 8443/28443, `scripts/qa/live.py:116,280,291` gọi lab. Đã tách replay ở `AGENTS.md:83,122–128,202,243` và `.agents/skills/devflow-qa/SKILL.md:6–51`. Profile Playwright theo `scripts/qa/auth_fixture.py:102`. |
| C-03 | Đúng. `scripts/qa/e2e_stack.py:97–100,154–165` cũ bỏ nội dung untracked, bỏ qua infra và Gemini, ép mail local. Board vẫn khởi động khi thiếu storage là chủ ý theo `openspec/changes/archive/2026-12-31-t-085-five-service-migration/design.md:413–418`. Gate E2E kiểm tra thêm MinIO, hạ tầng, SMTP, AI, nguồn và fingerprint tại `e2e_stack.py:126–153,277–360`. `scripts/split/demo.sh:99–102,139` vẫn đóng gói JAR có sẵn, nên `--no-build` kiểm cả hash JAR. |
| C-04 | Đúng. `scripts/qa/e2e_account.py:85–92` cũ lưu muộn và luôn tạo workspace. `RateLimitProperties.java:82,86` giới hạn đăng ký 3/10 phút, tạo workspace 5/giờ. Dòng 70–163,187 của runner mới hỗ trợ Mailpit, lưu trạng thái trước đăng ký và verify, đăng nhập lại và chỉ lấy/tạo workspace khi bật AI. API liệt kê có tại `AuthController.java:94–98`. |
| C-05 | Đúng với chat. `AiChatEndpoint.java:139–141`, `frontend/src/i18n/areas/shell.vi.ts:81`, `ProjectSnapshot.java:65–68`, `ChatStreamService.java:48–49,268,307–312` xác nhận offline, trạng thái và chia đoạn sau xác thực. Giữ kiểm tra chữ “offline mode” cho board draft vì `DeterministicBoardDraftResponder.java:28` thực sự trả chuỗi đó. Xem `docs/e2e/P0_SMOKE_VI.md:44,50`. |
| C-06 | Đúng về rủi ro, chưa tái hiện thao tác gây gián đoạn. `e2e_stack.py:130–142,180,198` cũ bỏ qua cổng khi có container, mặc định SMTP thật và thiếu chốt khi mất marker. Dòng 205–268,362–388,402 hiện kiểm cổng/subnet và volume, mặc định local. `compose.split.smtp.yml:4–24` vẫn không lọc người nhận. Runner chỉ tạo alias của hộp test khi được bật rõ ràng, mời qua UI phải tuân theo quy tắc cùng hộp thư. |

## Nên sửa

| Mục | Kết luận và bằng chứng |
|---|---|
| S-01 | Đúng. `e2e_stack.py:160–163` cũ dùng urlopen trực tiếp. Dùng chung `scripts/split/ai_url.py:9–26` và tắt proxy, redirect ở `e2e_stack.py:285–313`. HTTP chỉ dành cho IPv4 riêng có cổng theo chính sách split. |
| S-02 | Đúng. Thay shlex ở dòng 46 cũ bằng parser giữ nguyên dấu #, nháy lẻ và khoảng trắng bên trong tại `e2e_stack.py:44–58`. |
| S-03 | Đúng. `e2e_stack.py:186–191` cũ lập plan trước khi rẽ nhánh. Dòng 409–411 hiện xử lý status/stop trước mọi lần đọc cấu hình test. |
| S-04 | Đúng. `scripts/qa/preflight.py:38–39` cũ chấp nhận OpenAI bất kể provider. Dòng 15,27–47 hiện dùng cùng `ai_config`, có `--testing-only` và không buộc mật khẩu GitHub. |
| S-05 | Đúng, trừ việc luôn có sẵn workspace là phụ thuộc dữ liệu. Xem `WorkspaceManagementPage.tsx:117`, `InvitationAcceptPage.tsx:158–159`, `BoardPage.tsx:2563`, `CreateBoardModal.tsx:105–122,340`, `NotificationItem.tsx:104–111`. Bảng quarantine và parked có ở migration V55, V56, V57 + V72, V58 của 4 service. Auth không tham gia transport theo `docs/SPLIT_STACK_LIMITATIONS.md:139–140`. Đã sửa P0 dòng 38–46. |
| S-06 | Đúng. Một lần chạy không cho p95. P0 dòng 48–50 và `E2E_FULL_TEST_DESIGN_2026-12-31_VI.md:96–114` tách kết luận chức năng, mốc AI 20 s, chỉ số ghi nhận và cách đo. |
| S-07 | Đúng về thiếu ca. Registry xác nhận tại `docs/product-registry/data/capabilities.json:3542,3557,7351,7366`. Phân biệt Origin rỗng/lạ trả 403 với native thiếu header được handshake theo `openspec/specs/realtime-gateway/spec.md:10–26`. Mốc 7 phút là quan sát demo theo `docs/SPLIT_STACK_LIMITATIONS.md:69–73`. Giới hạn 4/2 áp dụng cho đọc sâu từ xa theo `WorkspaceAuditService.java:86–92`. Đã bổ sung G08–G16 và các ca xuyên service ở thiết kế dòng 34–62. |
| S-08 | Xác nhận phần mã và mẫu. Không đối chiếu nội dung tệp riêng. `compose.split.web.yml:175`, `scripts/split/verify_stack.py:223`, `backend/service-ai/src/main/resources/application.properties:3` truyền và kiểm tra AI_REQUIRE_PROVIDER. `.env.testing.example:7–23,42–49` ghi biến model và opt-in GitHub. `scripts/split/README.md:238–266` yêu cầu binding riêng theo repo nên thông tin App đơn lẻ không đủ. |

## Nhỏ

| Mục | Kết luận và bằng chứng |
|---|---|
| N-01 | Đúng về traceback. `e2e_account.py:190–196` trả BLOCKED, không in nội dung lỗi. Gmail IMAP ở dòng 50–55 là tích hợp đã chọn cho mail thật theo `.env.testing.example:51–58`. Mailpit có nhánh riêng ở dòng 70. |
| N-02 | Đúng. Bản cũ chỉ có 3 test plan, nay `scripts/qa/test_e2e_stack.py:61–342` có thêm ca cấu hình, mạng, build và tài khoản. |
| N-03 | Đúng, có chủ ý. `compose.split.web.yml:74–92` luôn khai báo Mailpit, overlay SMTP chỉ đổi Auth và Notification. Giữ kiểm tra cổng ở cả hai mode và ghi rõ trong skill dòng 23–26. |
| N-04 | Đúng về cửa sổ thay đổi, chưa chứng minh image sai. `e2e_stack.py:376–392` kiểm tra lại nguồn và JAR trước khi ghi record. Test thay đổi giữa build tại `test_e2e_stack.py:242`. |
| N-05 | Đúng về độ cũ. `SETUP_E2E_AUDIT_2026-12-31_VI.md:3,26,32–35` là ảnh chụp develop. Preflight trên nhánh đã nhận OpenAI trước lần sửa này. `scripts/qa/providers.py:82` vẫn chỉ dùng Gemini cho lab, `browser.cjs:8` dùng cổng cố định, `setup-lab.sh:9,31` dựa vào host. Giữ báo cáo lịch sử, tách các công cụ đó khỏi P0. |

## Kiểm tra trước khi được phép rebuild

- `python3 -m unittest discover -s scripts/qa` qua 37/37. Bốn nhóm policy Deploy, Web, GitHubLogs, Overlay trong `scripts/split/test_stack.py` qua 65/65 với Compose bỏ qua dotenv. `:verifyModuleBoundaries` qua bằng JDK 21, offline, tắt Gradle problems report vì thư mục báo cáo cũ không cho ghi.
- Cả `DEVFLOW_EDGE_PORT=8444 python3 scripts/qa/e2e_stack.py check` và lần bỏ biến đều phát hiện `https://devflow.localhost:8444`, trả BLOCKED (2) trước khi đọc cấu hình riêng do build cũ thiếu fingerprint. Ép 8443 bị chặn vì sai cổng. Nhánh READY được kiểm bằng fixture.
- Không dựng lại hoặc thay đổi stack, không gửi mail/Discord, không kiểm tra provider thật, tài khoản thật hoặc chạy P0 trên trình duyệt. Cần một lần dựng đầy đủ được cho phép để kiểm tra READY thật.

## Chạy P0 ngày 01/01/2027

Sau khi được duyệt rebuild và gửi mail tới alias test, đã dựng lại riêng `devflow-e2e` tại 8444. Lần đầu bị chặn do parser giữ cả chú thích cuối dòng trong URL. Đã sửa cách đọc chú thích, giữ dấu `#` trong chuỗi và chạy lại 38/38 test QA. Hai lệnh check có và không có biến cổng đều báo READY trước và sau smoke.

Lượt `P0-20270101-0057` qua 11/11 ca chức năng bằng Chromium QA với kho tin cậy TLS riêng vì Orca từ chối chứng chỉ tự ký. Tạo 1 workspace, 1 board, 4 cột và 1 task. Thư mời thật tới B trong vòng 8,93 s. B thấy thẻ sau 1,21 s, chuông sau 1,24 s. A thấy thẻ đổi cột sau 0,88 s. Chat đúng trạng thái và người phụ trách, đoạn đầu 4,42 s vượt mốc theo dõi 3 s, END 4,51 s trong hạn 20 s. Không thấy ERROR hoặc 5xx trong log, hai bảng quarantine và parked ở 4 DB đều rỗng. Chưa đo LCP cache lạnh hay p95. Bằng chứng riêng tại `~/.local/state/devflow-e2e/runs/P0-20270101-0057/report.md`.
