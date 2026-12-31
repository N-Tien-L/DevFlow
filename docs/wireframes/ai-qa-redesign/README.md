# Hỏi đáp dự án: bản phác luồng mới

Mở [index.html](index.html) trong trình duyệt. Dữ liệu là minh hoạ, "hôm nay" là 01/01/2027. Bản phác không gọi AI và không gọi máy chủ.
Trạng thái: **chủ sản phẩm đã duyệt ngày 01/01/2027**, chưa đưa vào Component Gallery hay ứng dụng thật.
Thiết kế của cả bốn nhóm: [AI_REDESIGN_DESIGN_2027-01-01_VI.md](../../reviews/AI_REDESIGN_DESIGN_2027-01-01_VI.md).

## Luồng

1. Mở khung: việc cần chú ý, thay đổi từ hôm qua, câu hỏi gần đây. 0 token.
2. Câu hỏi được luật đổi thành bộ lọc, chỉ khi hiểu trọn câu. Code tìm thẻ, trả một câu kết luận và danh sách thẻ. 0 token.
3. Câu lạ: LLM điền bộ lọc từ câu hỏi, không nhận dữ liệu board. Code kiểm tra lại rồi tìm.
4. Hỏi tiếp: sửa bộ lọc của câu trước, tô màu phần vừa đổi.
5. Câu nhận định: số liệu do code hiện ngay, LLM diễn giải sau và ghi rõ dựa vào thẻ nào.
6. Không trả lời được: câu chưa rõ thì đưa lựa chọn, thiếu dữ liệu thì nêu thiếu gì, không có kết quả thì gợi ý bỏ điều kiện.

## Quyết định đã duyệt

- Mặc định trả lời trong board đang xem, thay cho cả workspace như hiện nay.
- Đổi tên "Trợ lý AI" thành "Hỏi dự án" ở khung này.
- Không lưu câu trả lời. Chỉ nhớ câu hỏi gần đây trên trình duyệt.
- Tra cứu không trừ lượt AI.

## Ngoài phạm vi

Chào hỏi và phân biệt ý định (nhánh `feature/chat-intent-model`), phân loại lỗi CI (`ci-failure-routing`), chia việc trong chat (nhóm Lập kế hoạch), trợ lý trong thẻ (PR 212).

## Việc phải bổ sung khi làm thật

- `boardFilters.ts` chưa lọc theo trạng thái, sprint, CI hay PR, nên nút "Lọc board theo kết quả này" cần truyền danh sách thẻ hoặc thêm điều kiện.
- Dữ liệu cho AI chưa có board của từng thẻ và lịch sử thay đổi. PR và CI chỉ đọc được từng thẻ.
