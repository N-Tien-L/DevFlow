# Thiết kế lại bốn nhóm tính năng AI

Chủ sản phẩm duyệt ngày 01/01/2027. Nền: `origin/develop` tại `4223c105`.
Đây là đầu vào cho OpenSpec, không thay OpenSpec. Các dòng "Kiểm tra" là điều chưa chắc, phải xem lại trong code trước khi dựa vào.

## Nguyên tắc chung

1. Code và luật làm trước, 0 token. LLM chỉ làm phần còn lại, với đúng ngữ cảnh cần thiết.
2. Không gọi AI khi người dùng chỉ đang xem.
3. Số đếm luôn do code tính. Câu trả lời dẫn tới thẻ thật.
4. AI chỉ đề xuất. Chỉ ghi dữ liệu sau khi người dùng xác nhận.
5. Monolith và năm service dùng chung một phần xử lý trong `*-impl`. Demo chạy trên bản năm service.
6. Mỗi nhóm có cờ riêng. Đang làm thì tắt. Khi đã chạy demo và test đạt hết thì **đổi mặc định thành bật** ngay trong PR của nhóm đó. Cờ vẫn giữ để tắt nhanh khi có sự cố; khi tắt, hành vi như trước.
7. Giữ kiểm tra quyền, chống chèn lệnh, giới hạn lượt gọi và nút dừng.
8. Đo loại câu hỏi và lý do thất bại, không ghi nội dung câu hỏi.

## Nhóm 1: Hỏi dự án

Bản phác đã duyệt: `docs/wireframes/ai-qa-redesign/` (9 cảnh). Giao diện thật phải giống bản phác, so bằng ảnh chụp cặp.

- Mở khung: việc cần chú ý, thay đổi từ hôm qua, câu hỏi gần đây. 0 token.
- Luật đổi câu hỏi thành bộ lọc **chỉ khi hiểu trọn câu**. Code tìm thẻ rồi trả một câu kết luận, danh sách thẻ bấm được, bộ lọc sửa được và nút "Lọc board theo kết quả này".
- Câu lạ: LLM chỉ điền bộ lọc từ câu hỏi và danh sách trường, không nhận dữ liệu board. Code kiểm tra tên người, sprint rồi mới tìm.
- Hỏi tiếp ("Thế còn Quốc Bảo?") sửa bộ lọc của câu trước.
- Câu nhận định: số liệu của code hiện ngay, LLM diễn giải sau và ghi rõ dựa vào thẻ nào. Tốn 1 lượt AI, dừng được.
- Không trả lời được: chưa rõ thì đưa lựa chọn; thiếu dữ liệu thì nêu thiếu gì; không có kết quả thì gợi ý bỏ điều kiện.
- Đã chốt: phạm vi mặc định là board đang xem; đổi tên khung "Trợ lý AI" thành "Hỏi dự án"; không lưu câu trả lời, chỉ nhớ câu hỏi gần đây trên trình duyệt; tra cứu không trừ lượt AI.
- Bỏ: gửi cả snapshot theo mặc định, lượt gọi NLI thứ hai, streaming giả, ba câu mẫu cố định.

Thiếu cần bổ sung:
- `frontend/src/board/boardFilters.ts` chưa lọc theo trạng thái, sprint, CI, PR.
- Dữ liệu AI đọc từ Board (`BoardApplication`, đọc `ai-tasks`) chưa có board của từng thẻ và lịch sử thay đổi. Lịch sử có ở `board_audit_events` và `/boards/{boardId}/activity`.
- Đọc `task-git` của bản năm service chỉ lấy từng thẻ, dù `findTaskGitSummaries` nhận danh sách.
- Không có dữ liệu người được mời review. "PR nào chờ tôi review" phải trả lời là thiếu dữ liệu.
- Demo chỉ có 8 việc hoàn thành: đưa số liệu, không dự báo ngày xong.

Thứ tự: trả lời kèm thẻ và phạm vi; tra cứu bằng code và hỏi tiếp; thay đổi, PR, CI; câu nhận định.

## Nhóm 2: Trợ lý trong thẻ

Code: `ai-impl/.../assistant/`, `TaskSummaryService`, `fix/AiChecklistService`, `frontend/src/components/ChatPanel.tsx` (`actionsFor`).

- "Đang bị chặn bởi gì?" do code trả lời: thẻ chặn (`task_links`), CI lỗi, PR chưa merge, quá hạn, chưa có người nhận. 0 token. Hiện AI chỉ nhận cờ "Marked as blocked".
- Tóm tắt được lưu cho cả nhóm kèm mã băm của đầu vào và ngôn ngữ. Nội dung không đổi thì đọc lại, 0 token. Đổi thì báo "đã cũ", chỉ tạo lại khi có người bấm. Hai người bấm cùng lúc chỉ tốn một lượt gọi. Người không có quyền xem thẻ không đọc được. Xoá theo thẻ và workspace.
- Tóm tắt được thẻ chỉ có mô tả (hiện trả `AI_SUMMARY_NO_INPUT`) và luôn có nút dễ thấy.
- Checklist đọc mô tả, bình luận và mục đã có để không trùng. Hiện chỉ nhận tiêu đề, trạng thái và tóm tắt CI.
- Dùng chung khung "Hỏi dự án" với ba phạm vi: Thẻ, Board, Workspace. Câu hỏi về dự án khi đang mở thẻ phải trả lời theo dự án, hoặc nói rõ phạm vi và cho đổi.
- Giữ nguyên phần phân tích lỗi CI và cách sửa của nhóm từ PR 212.

## Nhóm 3: Lập kế hoạch

Code: `breakdown/TaskBreakdownService`, `draft/BoardDraftService`, `TaskProposalCard.tsx`, `AiBoardDraftModal.tsx`.

- Tìm thẻ giống trước khi gọi AI, bằng `pg_trgm`, 0 token. Có thì hỏi: mở thẻ cũ hay vẫn chia. Kiểm tra: extension có ở Board DB của bản năm service không, và lọc bỏ dấu ra sao. Test H2 không có `pg_trgm`, cần Testcontainers.
- Ngưỡng giống nhau lấy từ một bộ cặp tiêu đề tự gán nhãn, ghi rõ độ chính xác và độ phủ đo được. Mẫu bắt buộc: "Thanh toán VNPay" phải ra T-017.
- Đưa tối đa 5 thẻ giống nhất vào ngữ cảnh, thay cho 10 thẻ đầu board.
- AI trả 1 đến 6 thẻ, hoặc tối đa 3 câu hỏi khi yêu cầu chưa rõ ("Làm cho app tốt hơn").
- Một bảng duyệt chung: chọn thẻ, sửa tiêu đề, người, hạn, sprint, ưu tiên rồi tạo một lần. Lỗi một thẻ không tạo trùng khi thử lại. Checklist thành mục checklist thật, không dán vào mô tả.
- AI không đoán điểm. Người dùng tự nhập.
- Mở được từ board, từ thẻ và từ khung hỏi.
- Tạo board có thêm số người và thời hạn (tuỳ chọn), hiện tiến độ, lý do không lập được theo ngôn ngữ người dùng. Chưa có điểm nên chỉ so số việc với số người và số ngày, không kết luận chắc chắn.

## Nhóm 4: Cảnh báo trễ hạn

Code: `risk/DeadlineRiskRules`, `DeadlineRiskFlagger`, `DeadlineRiskScanJob`, `RiskData`; `board-api/TaskDeadlineCandidate`; `service-ai/.../AiRiskJobs`; `notificationText.ts`.

- Vẫn dùng luật, 0 token. Không gọi là ML.
- Đầu vào thêm: điểm, ưu tiên, thẻ chặn chưa xong, CI lỗi, PR, tổng việc đang mở của người nhận. Đọc CI/PR hỏng thì vẫn chạy với phần còn lại.
- Giá trị khởi điểm, đặt trong cấu hình: thẻ từ 5 điểm hoặc ưu tiên cao nhất báo trước 3 ngày; thẻ bị chặn hoặc CI lỗi nâng một mức. Mẫu bắt buộc: T-017 (khẩn cấp, 8 điểm, đang làm, hạn 03/01) phải có cảnh báo từ 31/12.
- Lưu mã lý do và số liệu, hiển thị theo ngôn ngữ người đọc. Thông báo trên web hiện bỏ mất lý do.
- Nhãn kèm lý do trên thẻ và trong "Việc cần chú ý" của khung Hỏi dự án. Nhãn mất khi hết rủi ro.
- Thẻ chưa giao ai: chỉ hiện nhãn, không gửi thông báo.
- Mức cao báo ngay. Mức còn lại gom một lần mỗi ngày cho mỗi người. Viết tách khỏi phần giữ thông báo CI.

## Không làm, vì phiên khác đang làm

| Việc | Ở đâu | Quy tắc |
|---|---|---|
| Phân loại ý định bằng model | `feature/chat-intent-model` | Không sửa `ChatIntentClassifier`. Trong `ChatStreamService` chỉ sửa phần sau bước phân loại |
| Phân loại lỗi CI, chạy lại CI, giữ thông báo CI | `feature/ci-failure-routing`, `feature/ci-failure-model` | Chỉ đọc trạng thái CI đã có. Không thêm loại lỗi CI vào tab AI |
| Cài GitHub App (T-070) | worktree `t070-app`, chưa commit | Không đụng. Có thể xung đột ở `App.tsx`, bảng route gateway và Product Registry |

Migration: lớn nhất trên develop là V90, dùng chung một dãy số cho monolith và các service. Các nhánh trên cũng sẽ thêm migration, ai merge sau thì đánh số lại.

## Đã kiểm tra trên máy

- Build được trong worktree sạch với `JAVA_HOME=$HOME/.agents/skills/devflow-local/runs/jdk21` (`:verifyModuleBoundaries`, `:ai-impl:compileJava`). Java mặc định là 25 và Gradle 8.14 không chạy được. Checkout chính vướng quyền ở `backend/build`, đừng build ở đó.
- Máy có khoảng 16 GB RAM trống. Chỉ chạy một Gradle và một stack Docker cùng lúc.
- `e2e_stack.py check` đang báo `BLOCKED build or network layout does not match` với stack `devflow-e2e` ở cổng 8444.
- Chưa chạy AI thật. Số đo cũ nằm trong `docs/reviews/AI_CHAT_GAPS_2026-12-29_VI.md`.
