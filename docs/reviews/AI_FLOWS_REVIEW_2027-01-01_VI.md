# Rà soát các luồng AI, trừ phần lỗi CI

- **Ngày:** 01/01/2027. **Nền code:** `origin/develop` tại `1460bd59`, sau khi merge PR 216, 217, 218.
- **Cách làm:** đọc code. Không gọi AI thật, không chạy demo, không sửa code sản phẩm.
- **Ký hiệu:** `[code]` là đã thấy trong code. `[mô phỏng]` là tính lại công thức bằng script nhỏ. `[đo cũ]` là số trong tài liệu trước. `[đoán]` là suy ra, chưa kiểm chứng.
- **Đường dẫn:** `ai/` = `backend/ai-impl/src/main/java/io/devflow/ai/internal/`, `web/` = `frontend/src/`.

## 1. Kết luận

1. Có **8 luồng và cổng MCP** cho công cụ ngoài. Bảy luồng có thể gọi LLM, gồm cả chat cũ còn nằm dưới khung mới. Cảnh báo trễ hạn chỉ dùng luật.
2. Thiết kế mới đúng hướng. Điểm yếu lớn nhất nằm ở **chỗ nối giữa khung mới và chat cũ**: gõ "chia việc…" hoặc "xin chào" là rơi sang luồng cũ và ở lại đó.
3. Nút **"Chia thành nhiều thẻ"** trong thẻ đang tự mâu thuẫn: không gửi mô tả thẻ, và còn đưa chính thẻ đó vào danh sách "đừng lặp lại".
4. Chưa luồng nào đo được **AI trả lời đúng bao nhiêu** hoặc **người dùng có nhận đề xuất không**.
5. Nên làm trước: **Lập kế hoạch**, gồm cả chỗ nối với khung hỏi. Lý do ở mục 5.

## 2. Bảng tổng quan

| # | Luồng | Người dùng mở từ đâu | Gọi LLM khi nào | Đường cũ còn sống? |
|---|---|---|---|---|
| 1 | Hỏi dự án | Khung "Hỏi dự án" | Luật không hiểu câu; hoặc cần diễn giải sprint | Có: `PROJECT_QA` |
| 2 | Chat cũ (STOMP) | Không có nút riêng; khung mới tự chuyển sang | Mọi câu trừ lời chào | Chính nó là đường cũ |
| 3 | Trợ lý trong thẻ: chặn bởi gì, hỏi tự do, soạn bình luận | Nút AI trong thẻ | Hỏi tự do và các nút; "chặn bởi gì" không gọi | Có: hành động `WHAT_BLOCKS` |
| 4 | Tóm tắt thẻ | Trong khung của thẻ | Chỉ khi bấm tạo | Có: `/tasks/{id}/summary` |
| 5 | Checklist AI | Nút trong khung của thẻ | Mỗi lần bấm | Không, nhưng có 2 cửa vào |
| 6 | Lập kế hoạch | Nút trên board, trong thẻ, trong khung hỏi | Khi không có thẻ giống, hoặc bấm "vẫn lập" | Có: `TaskBreakdownService` |
| 7 | Tạo board từ mô tả | Nút "Tạo board bằng AI" | Mỗi lần bấm | Không |
| 8 | Cảnh báo trễ hạn | Thông báo tự đến | **Không bao giờ** | Không; bản thiết kế mới chưa làm |
| + | MCP | Công cụ lập trình (Claude Code, Cursor) | Chỉ `queryProject` | `queryProject` chạy đường cũ |

**Ngoài phạm vi**, phiên khác giữ: `CI_SUMMARY`, `SUGGESTED_FIX`, phân tích lỗi CI, hai nút `EXPLAIN_MORE` và `DRAFT_FIX`, mô hình ý định chat.

**Phần dùng chung:** mọi lượt LLM đi qua `ai/llm/AiChatGateway.java` (thử lại, ngắt mạch, đếm token). Mỗi người có **10 lượt / 10 phút cho tất cả tính năng** (`application.yml`, `rate-limit`). Lượt tính theo lần bấm, không theo token. Bộ đếm nằm trong RAM.

## 3. Từng luồng

### 3.1. Hỏi dự án

- **Người dùng làm gì:** mở khung, thấy số việc quá hạn, CI lỗi, bị chặn, chưa giao và thay đổi từ hôm qua. Gõ câu hỏi, nhận danh sách thẻ bấm được.
- **Luật:** `QuestionRules` chỉ trả lời khi hiểu trọn câu. Code đếm và lọc.
- **LLM, lượt 1 (`PROJECT_FILTER`):** chỉ nhận câu hỏi, không nhận dữ liệu board. LLM điền bộ lọc, code tra tên người và sprint.
- **LLM, lượt 2 (`PROJECT_EXPLANATION`):** diễn giải sprint từ số liệu code đã tính và tối đa 4 thẻ rủi ro.
- **Kiểm tra:** giá trị lạ bị từ chối; mã thẻ trong lời diễn giải phải nằm trong dữ liệu đã gửi (`ai/ask/AskModel.java:166`).
- **Khi lỗi:** tra cứu bằng luật vẫn chạy, AI hỏng thì báo và có nút thử lại.

| Điểm yếu | Bằng chứng | Mức |
|---|---|---|
| Câu hỏi tiếp mà luật không hiểu thì LLM **không biết câu trước**. "Thế còn mấy cái gấp bên kho?" mất ngữ cảnh | `ai/ask/ProjectAskService.java:134` gọi `model.read(question, facts)`, bỏ `previous` `[code]` | Vừa |
| Câu nhận định nói theo cách lạ tốn **2 lượt**, thiết kế ghi 1 | Lượt 1 ở `ProjectAskService.java:129`, lượt 2 ở `:113`, giao diện tự gọi ở `web/components/ask/AskPanelBody.tsx:134` `[code]` | Nhỏ |
| Lời diễn giải chỉ bị kiểm tra mã thẻ, **không kiểm tra con số** | `AskModel.java:160-170`; prompt có cấm nhưng code không chặn `[code]` | Vừa |
| Lời chào cũng tải toàn bộ việc và dữ liệu Git trước khi nhận ra là lời chào | `ProjectAskService.java:96` chạy trước `:125` `[code]` | Nhỏ |
| Không phân biệt vì sao "chưa hiểu": ngoài chủ đề, thiếu trường lọc, hay LLM trả sai | Ba nhánh đều thành `UNKNOWN` + `USED` ở `:135-140` `[code]` | Vừa |
| Không có bộ câu hỏi chấm điểm LLM điền bộ lọc. Luật thì có test | Test chỉ có `QuestionRulesTest`, `ProjectAskServiceTest` `[code]` | Vừa |

### 3.2. Chat cũ

- **Khi nào chạy:** khung mới gặp lời chào hoặc yêu cầu chia việc thì trả `CHAT`, rồi giao diện gửi lại câu đó qua WebSocket.
- **Bên trong:** bộ luật 3 ý định. Lời chào là câu cố định. Chia việc gọi `TaskBreakdownService`. Câu còn lại gọi `ProjectQueryService`: gửi cả ảnh chụp board cho LLM, có thể gọi LLM lần hai để kiểm tra.
- **Khi lỗi:** trả mã lỗi, có nút thử lại.

| Điểm yếu | Bằng chứng | Mức |
|---|---|---|
| **Kẹt ở luồng cũ.** Sau một lời chào, mọi câu sau đi qua `PROJECT_QA`, kể cả "việc nào quá hạn?" vốn 0 token. Chỉ thoát khi bấm về trang đầu | `web/components/ChatPanel.tsx:692` bật `chatting`, `:190` dùng nó, `:265` là chỗ duy nhất người dùng tự tắt được khi không mở thẻ; server đi `ai/ChatStreamService.java:296-301` `[code]`. Giá: khoảng 3.000 token so với 0 `[đo cũ]` | **Cao** |
| Người dùng không biết mình đã đổi luồng: ô nhập giữ cùng dòng gợi ý | `ChatPanel.tsx:726` `[code]` | Vừa |
| **Trả lời nhầm thẻ.** Mở thẻ, đổi phạm vi sang Board, gõ "chia việc…" thì câu vẫn kèm mã thẻ cũ, AI bàn về thẻ cũ thay vì chia việc | `ChatPanel.tsx:214` không xét `beyondTask`; `ChatStreamService.java:269-280` `[code]` | **Cao** |
| Chữ hiện dần là giả: có đủ câu trả lời rồi mới cắt nhỏ để gửi | `ChatStreamService.java:339-356` `[code]` | Nhỏ |

Ghi chú đối chiếu báo cáo (mục 5, C2, C3, C5, C7) nói đúng những điểm này; tôi đã kiểm lại. Điểm bổ sung là **việc kẹt lại sau một lời chào**, nên C3 đáng ưu tiên hơn mức "còn một cửa vào cũ".

### 3.3. Trợ lý trong thẻ

- **Người dùng làm gì:** mở thẻ, xem "đang bị chặn bởi gì", hỏi tự do, hoặc bấm soạn bình luận.
- **Luật, 0 token:** thẻ chặn, CI lỗi, PR chưa merge, quá hạn, chưa có người nhận (`ai/taskhelp/TaskBlockersService.java:45-86`).
- **LLM nhận:** tiêu đề, trạng thái, hạn, cờ bị chặn, mô tả 1.500 ký tự, 8 bình luận mới nhất, lỗi CI, commit và PR.
- **Kiểm tra:** chỉ độ dài và làm sạch ký tự (`ai/assistant/AssistantValidator.java:21-23`).
- **Khi lỗi:** thiếu bình luận hoặc CI thì vẫn trả lời; không đọc được thẻ thì dừng. Riêng Git đọc hỏng thì AI **không được báo**.

| Điểm yếu | Bằng chứng | Mức |
|---|---|---|
| LLM không nhận **người làm, ưu tiên, điểm, sprint, checklist, tên thẻ đang chặn**. Hỏi "ai làm thẻ này?" hay "còn bước nào?" thì không có dữ liệu | `ai/assistant/TaskAiContextLoader.java:65-75` `[code]` | **Cao** |
| Cùng một khung có hai nguồn: thẻ "chặn bởi gì" biết rõ T-x, còn ô hỏi chỉ biết "Marked as blocked" | `TaskAiContextLoader.java:71-73` so với `TaskBlockersService.java:63-72` `[code]` | Cao |
| Hạn gửi theo **ngày UTC**. Hạn từ 0 đến 7 giờ sáng giờ Việt Nam bị lùi một ngày | `TaskAiContextLoader.java:69`; giờ chính xác có ở `TaskPlanning.dueAt` `[code]` | Vừa |
| Git đọc hỏng chỉ ghi log, AI có thể nói như thể chưa có PR | `TaskAiContextLoader.java:163-166` `[code]`; câu trả lời sai là `[đoán]` | Vừa |
| Câu trả lời có thể nhắc mã thẻ hoặc PR không tồn tại mà không bị chặn. Luồng 3.1 có chặn mã thẻ | `AssistantValidator.java:21-23` `[code]` | Vừa |
| Đọc "chặn bởi gì" cho một thẻ phải tải dữ liệu cả workspace; trên 2.000 thẻ có thể từ chối | `TaskBlockersService.java:51`, `:58`, `:70` `[code]` | Nhỏ |

### 3.4. Tóm tắt thẻ

- **Người dùng làm gì:** xem bản tóm tắt chung của nhóm. Bấm để tạo, hoặc tạo lại khi bản cũ đã lỗi thời.
- **Luật:** so mã băm đầu vào để biết bản cũ. Hai người bấm cùng lúc chỉ tốn một lượt (`ai/taskhelp/SavedTaskSummaryService.java:84-87`).
- **LLM nhận:** mô tả 2.000 ký tự, bình luận trong ngân sách, Git và CI. Bí mật được che trước khi lưu.
- **Khi lỗi:** Git hỏng thì không tạo mới, vẫn đọc được bản đã có.

Đây là luồng **chắc nhất**. Đo cũ: 4/4 bản tóm tắt đúng.

| Điểm yếu | Bằng chứng | Mức |
|---|---|---|
| "Việc tiếp theo" không biết checklist, hạn và thẻ chặn, nên có thể gợi ý bước đã tick | `ai/summary/TaskSummaryPrompts.java:61-77`; đầu vào ở `TaskSummaryService.java:190-201` `[code]`; hậu quả `[đoán]` | Vừa |
| Mỗi quyết định không dẫn về bình luận gốc, người đọc khó kiểm | `SavedTaskSummaryService.java:52-54` `[code]` | Nhỏ |
| Thêm một bình luận "ok" cũng làm bản tóm tắt thành "cũ" | Mã băm lấy mọi bình luận, `:148-153` `[code]` | Nhỏ |
| Đường cũ không lưu, web không còn gọi | `ai/summary/TaskSummaryController.java:33` `[code]` | Nhỏ |

### 3.5. Checklist AI

- **Người dùng làm gì:** bấm tạo checklist, xem, sửa, lưu. Có thể yêu cầu AI sửa lại.
- **LLM nhận:** tiêu đề, trạng thái, mô tả 1.500 ký tự, 8 bình luận, mục đã có, tóm tắt CI nếu có.
- **Kiểm tra:** số mục, độ dài, bỏ mục trùng chữ. Mục đã đủ thì báo đã đủ.
- **Khi lỗi:** không đọc được checklist cũ thì dừng; không đọc được bình luận thì vẫn chạy.

| Điểm yếu | Bằng chứng | Mức |
|---|---|---|
| **Phản hồi bị mất.** Backend có chỗ ghi nhận/sửa/từ chối, nhưng trợ lý làm rơi `answerId`, web không gửi kết quả, cờ cũng mặc định tắt | `ai/assistant/AssistantService.java:109-111`; `AssistantActionResponse` không có `answerId`; `service-ai/.../application.properties:30` `[code]` | **Cao** |
| Thẻ không có mô tả thì AI vẫn phải đưa ra ít nhất 1 mục, không được hỏi lại hay nói thiếu dữ liệu | `ai/fix/AiChecklistPrompts.java:33-37`, `AiChecklistValidator.java:35` `[code]`. Trước đây từng tự đoán nghĩa thẻ `[đo cũ]` | Vừa |
| Trùng ý nhưng khác chữ thì lọt | `AiChecklistValidator.java:46-52` chỉ so chữ đã bỏ dấu `[code]` | Nhỏ |
| Trừ lượt trước khi kiểm tra thẻ tồn tại hay đã lưu trữ | `ai/fix/AiChecklistService.java:121` trước `:123-128` `[code]` | Nhỏ |

Việc thêm mô tả vào đầu vào đã sửa lỗi lớn nhất trong lần đo 29/12, nhưng **chưa đo lại**.

### 3.6. Lập kế hoạch

- **Người dùng làm gì:** nhập yêu cầu. Nếu có thẻ giống thì chọn mở thẻ cũ hoặc vẫn lập. Nếu yêu cầu mơ hồ thì trả lời 1–3 câu. Sau đó duyệt một bảng và tạo một lần.
- **Luật:** so tiêu đề theo cụm 3 ký tự, ngưỡng 0,71, 0 token.
- **LLM nhận:** yêu cầu, câu trả lời, tối đa 5 tiêu đề gần nhất.
- **Kiểm tra:** chặt. Sai quy tắc thì gửi lại lý do cho LLM sửa, tối đa 2 lần. Chỉ ghi sau khi người dùng duyệt, thử lại không tạo trùng.
- **Khi lỗi:** giữ nội dung đã nhập, có đếm ngược khi hết lượt.

| Điểm yếu | Bằng chứng | Mức |
|---|---|---|
| **Chia từ thẻ không gửi mô tả.** LLM chỉ nhận "Chia thẻ T-017 (Thanh toán VNPay) thành các thẻ nhỏ hơn" | `ChatPanel.tsx:494-497`, `web/i18n/areas/planning.vi.ts:79`; request không có mã thẻ gốc, `web/components/planning/PlanTasksModal.tsx:102-104` `[code]` | **Cao** |
| **Lời dặn mâu thuẫn.** Chính thẻ cần chia đứng đầu danh sách "thẻ đã có, đừng lặp lại, chỉ lập phần còn thiếu" | `ai/plan/PlanService.java:105`, `PlanPrompts.java:27`. Với "Thanh toán VNPay" và "Gửi email xác nhận đơn hàng", thẻ gốc đều đứng thứ nhất `[mô phỏng]`. LLM có lập sai hay không là `[đoán]` | **Cao** |
| **Gõ vào khung hỏi thì chạy bản cũ:** không tìm thẻ giống, không hỏi lại. Bản cũ mặc định cũng không nhận tiêu đề thẻ đang có | `ChatStreamService.java:288-295`; `application.yml`, `backlog-context-enabled: false` `[code]` | **Cao** |
| Danh sách "gần nhất" nhận cả thẻ hầu như không liên quan và không ghi trạng thái | `ai/plan/SimilarTitles.java:69-71` lấy mọi điểm trên 0. "Trang giỏ hàng" vẫn lọt với điểm 0,06 `[mô phỏng]` | Vừa |
| Chỉ bắt trùng theo chữ: "Thêm cổng thanh toán" và "Thanh toán VNPay" được 0,48, không báo | `SimilarTitles.java:21` `[mô phỏng]`. Độ chính xác 0,94 và độ phủ 0,87 đo trên chính bộ dùng để chỉnh ngưỡng | Vừa |
| Workspace trên 2.000 thẻ chỉ tìm một phần mà không báo | `PlanService.java:82-97` không xét `totalTasks` `[code]` | Nhỏ |
| Không đo được tỉ lệ thẻ giữ, sửa, bỏ. Bản mới và cũ dùng chung nhãn đo | `PlanService.java:77`, `:103`; `PlannedTasksService` không có số đo `[code]` | Vừa |

### 3.7. Tạo board từ mô tả

- **Người dùng làm gì:** nhập mô tả, có thể thêm số người và hạn chót. Duyệt, sửa, lưu.
- **LLM nhận:** mô tả, số người, số ngày, ngôn ngữ. Trả 2–6 cột, 1–12 thẻ.
- **Kiểm tra:** chặt về cấu trúc. Mô tả vô nghĩa thì AI nêu lý do.
- **Khi lỗi:** giữ mô tả, cho thử lại. Lưu có khoá chống tạo trùng.

| Điểm yếu | Bằng chứng | Mức |
|---|---|---|
| Chậm nhất, trung vị 12 giây. Khi chờ chỉ có một dòng chữ | `web/components/board/AiBoardDraftModal.tsx:718-720` `[code]`; thời gian `[đo cũ]` | Vừa |
| Trả sai cấu trúc thì gọi lại y nguyên, không nói sai ở đâu. Luồng 3.6 có nói | `ai/draft/BoardDraftService.java:123-148` `[code]` | Vừa |
| Thẻ không có ưu tiên và checklist, dù luồng 3.6 đã có | `ai/draft/BoardDraftLlmOutput.java:27` `[code]` | Vừa |
| Để AI tự đặt cột và có thể đặt thẻ khởi đầu vào cột "Xong" | `BoardDraftValidator.java:116-122` chỉ kiểm chỉ số cột `[code]`; có xảy ra không là `[đoán]` | Nhỏ |
| "Hôm nay" theo múi giờ máy chủ, mặc định UTC | `BoardDraftService.java:106-110` `[code]` | Nhỏ |

### 3.8. Cảnh báo trễ hạn

- **Người dùng làm gì:** không làm gì. Mỗi giờ hệ thống quét và gửi thông báo.
- **Luật:** quá hạn hoặc chưa làm mà còn 24 giờ là cao; đang làm còn 24 giờ hoặc chưa làm còn 72 giờ là vừa; nhịp làm chậm là thấp (`ai/risk/DeadlineRiskRules.java:60-81`).
- **LLM:** không có. Đừng gọi là AI khi trình bày.
- **Khi lỗi:** lỗi một thẻ không dừng cả lượt quét. Có số đo cho từng lượt.

| Điểm yếu | Bằng chứng | Mức |
|---|---|---|
| Không biết điểm, ưu tiên, thẻ chặn, CI. Thẻ khẩn 8 điểm đang làm chỉ được báo trước 24 giờ | `backend/board-api/.../TaskDeadlineCandidate.java`, `DeadlineRiskRules.java:73-75` `[code]` | **Cao** |
| Thẻ chưa giao cho ai thì không bao giờ được quét | `backend/board-impl/.../repository/TaskRepository.java:117` lọc `assigneeId is not null` `[code]` | Vừa |
| **Web bỏ mất lý do.** Người dùng chỉ thấy "có nguy cơ trễ hạn" | `web/components/notification/notificationText.ts:51-52` `[code]` | **Cao** |
| Lý do chỉ có tiếng Anh, ví dụ "Due in 71 hours and not started" | `ai/risk/RiskReason.java:13-19` `[code]` | Vừa |
| Cờ rủi ro lưu trong DB nhưng không có nhãn trên thẻ và khung hỏi | Không có API đọc `ai_deadline_risk_flags` cho giao diện `[code]` | Vừa |
| Khung hỏi có cách xếp rủi ro riêng, khác luật này | `ai/ask/ProjectDigest.java:85-95` `[code]` | Vừa |
| Không đo cảnh báo đúng hay thừa | Chỉ đếm số cờ, `DeadlineRiskScanJob.java:281-284` `[code]` | Vừa |

Nhóm 4 trong thiết kế đã duyệt xử lý gần hết bảng này. Tôi không đề xuất thiết kế khác.

### 3.9. MCP

- Bốn công cụ chỉ đọc: hỏi dự án, việc của tôi, lỗi CI theo lượt chạy, lỗi CI theo thẻ (`ai/McpToolConfig.java:56-117`). Kiểm tra token và quyền thành viên.

| Điểm yếu | Bằng chứng | Mức |
|---|---|---|
| `queryProject` vẫn gửi cả ảnh chụp board cho LLM, kể cả câu mà luật mới trả lời với 0 token | `McpToolConfig.java:66-67` → `ai/AiService.java:86-88` `[code]` | Vừa |
| "Việc của tôi" không có **mã thẻ** và ưu tiên, trong khi commit cần mã thẻ để liên kết | `ai/mcp/McpToolText.java:54-61` `[code]` | Vừa |
| Không có công cụ đọc mô tả một thẻ, nên trợ lý lập trình không biết phải làm gì | Danh sách công cụ ở trên `[code]` | Vừa |

## 4. Vấn đề chung

1. **Không đo chất lượng.** Có số lượt, token và độ trễ (`ai/llm/AiMetrics.java`), nhưng không có bộ chấm điểm cho prompt trong `develop`. Đổi prompt hay mô hình thì không biết tốt lên hay xấu đi. Bảng Grafana chỉ vẽ số lượt gọi, chưa vẽ token hay tỉ lệ 0 token.
2. **Hai bản song song ở bốn chỗ:** hỏi dự án, chia việc, tóm tắt, chặn bởi gì. Đây là chủ ý để tắt nhanh khi có sự cố. Chưa nên xoá trước ngày 04/01.
3. **Ngữ cảnh của thẻ được ghép ở ba nơi** với ba mức đầy đủ khác nhau: trợ lý, tóm tắt, checklist. Sửa một nơi không lan sang nơi khác.
4. **Giới hạn theo lượt, không theo token.** Một lượt hỏi board lớn từng tốn gấp 11 lần một checklist `[đo cũ]`.

## 5. Xếp hạng

Công sức: S là sửa nhỏ trong vài file, M là nhiều phần kèm test, L là thay đổi qua nhiều module.

| Hạng | Luồng | Giá trị | Rủi ro hiện tại | Công sức | Vì sao |
|---|---|---|---|---|---|
| **1** | **Lập kế hoạch + chỗ nối với khung hỏi** | Cao | Cao: sai thẻ, mất bước chống trùng | S–M | Lỗi rõ trong code, dễ gặp khi demo. Phần tốt đã có, chỉ cần dẫn người dùng vào đúng chỗ |
| 2 | Trợ lý trong thẻ | Cao | Vừa: thiếu dữ liệu cơ bản | S–M | Dữ liệu đã có sẵn ở Board, chỉ chưa gửi |
| 3 | Cảnh báo trễ hạn | Cao | Vừa: báo muộn, không rõ lý do | M–L | Thiết kế đã duyệt, 0 token. Chạm vào thông báo, nơi phiên CI cũng đang sửa |
| 4 | Checklist | Vừa | Thấp | S | Chủ yếu nối lại phản hồi để đo |
| 5 | Hỏi dự án | Cao | Thấp | S–M | Vừa làm xong, đã chạy tốt. Còn câu hỏi tiếp và bộ chấm |
| 6 | MCP | Vừa | Thấp | M | Chờ chốt câu hỏi mở số 3 trong ghi chú báo cáo |
| 7 | Tạo board | Vừa | Thấp | S–M | Ít dùng lại, mỗi dự án một lần |
| 8 | Tóm tắt thẻ | Vừa | Thấp | S | Đang tốt nhất, chưa cần động |

Giá trị và công sức là đánh giá của tôi, chưa có số liệu sử dụng thật.

### Nếu làm luồng số 1

1. Gõ "chia việc…" trong khung hỏi thì mở thẳng bảng Lập kế hoạch với câu vừa gõ. Việc này bỏ luôn lỗi trả lời nhầm thẻ cho yêu cầu chia việc.
2. Lời chào trả lời ngay trong khung hỏi, không chuyển sang chat cũ, nên không còn bị kẹt.
3. Chia từ thẻ thì gửi mã thẻ gốc. Backend đọc mô tả và checklist, loại thẻ gốc khỏi danh sách "đừng lặp lại".
4. Đặt mức điểm tối thiểu cho thẻ gần nhất và kèm trạng thái.
5. Đếm số thẻ được giữ, sửa, bỏ khi người dùng bấm tạo.

Việc 1 và 2 không sửa `ChatIntentClassifier`, nên không đụng phiên đang làm mô hình ý định. Khi mô hình đó xong, nó thay bước phân loại mà không đổi phần này.

**Cần bạn chốt trước khi code:** mở bảng ngay, hay hiện nút "Mở bảng lập kế hoạch" trong khung? Tôi nghiêng về **mở ngay**, vì chưa gọi AI và chưa ghi gì cho tới khi bấm "Lập kế hoạch".

### So với các quyết định đã có

Không có quyết định nào đã duyệt cần mở lại. Hai điểm cần biết:
- Ghi chú báo cáo xếp việc sửa chỗ nối vào "sau báo cáo". Tôi đồng ý về thứ tự, nhưng nên thêm lỗi **kẹt ở chat cũ** vào cùng đợt.
- Thiết kế nhóm 1 ghi câu nhận định tốn 1 lượt AI. Thực tế là 2 lượt khi luật không hiểu cách hỏi.

## 6. Chưa kiểm chứng

- Chưa chạy lại hai lỗi chỗ nối trên trình duyệt; kết luận từ đường đi của code.
- Chưa gọi LLM, nên chưa biết lời dặn mâu thuẫn ở 3.6 làm kế hoạch kém đi bao nhiêu.
- Số `[đo cũ]` lấy từ trước PR 217 và 218 với tóm tắt, checklist và tạo board.
- Kết quả `[mô phỏng]` dùng bản Python viết lại từ `SimilarTitles.java` và 7 tiêu đề mẫu, không phải dữ liệu thật.
