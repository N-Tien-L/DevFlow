# Review sau khi chốt đợt 3

Review inline tại HEAD 1882cb9 kèm worktree, đối chiếu origin/develop 91d6d5c. [Mốc tích hợp](PROTOTYPE.md) và [chỉnh dialog](polish.cfbkeD/REVIEW.md) cập nhật bản thử Gallery. Giữ mốc owner đã chốt. GAP-018 chỉ có snapshot hiện tại và lịch sử hoạt động. Công thức quá khứ thuộc GAP-051 đang hoãn.

## GAP-021 · Bộ lọc Quá hạn tính cả task đã hoàn thành

[Adapter](../../../component-gallery/src/product/board-review/model.ts#L267) chỉ so ngày hạn, trong khi `origin/develop:frontend/src/board/boardFilters.ts:56–57` loại statusCategory DONE. [Product](../../../component-gallery/src/product/index.tsx#L243) dùng list để lọc board. Tái hiện trực tiếp ở adapter, chưa kiểm tra bằng mắt trên UI. Chạy từ docs/component-gallery bằng Node hỗ trợ TypeScript.

```sh
node --input-type=module <<'JS'
import { initialTasks } from "./src/fixtures.ts";
import { sampleWorkspaces } from "./src/product/workspace/model.ts";
import { fixture, list } from "./src/product/board-review/model.ts";
const state = fixture(sampleWorkspaces(), initialTasks, "2026-12-22");
const done = state.boards.find(b => b.id === "platform").columns
  .filter(c => c.status === "DONE").map(c => c.id);
const result = list(state, {boardId:"platform", criteria:{due:"OVERDUE"}, size:50});
console.log(result.rows.filter(t => done.includes(t.columnId)).map(t => [t.id,t.due]));
JS
```

Kỳ vọng danh sách rỗng. Thực tế T-165 và T-160 cùng hạn 16/12/2026. Cần dùng category hiện tại của cột, kể cả cột tùy chỉnh. Kiểm tra preset khi chuyển vào và ra khỏi DONE. Giữ nghĩa riêng của TODAY, THIS_WEEK và khoảng hạn My Tasks.

## Lượt kiểm tra độc lập

Từ root, Gallery cổng 4180. Chạy `node docs/component-gallery/tests/batch-3-<tên>.mjs` cho từng dòng, cả sáu exit 0.

| Tên | Kết quả |
| --- | --- |
| model | 7/7 gồm preset nhiều nhãn |
| history | Back, Forward, hủy, bỏ nháp và sau lưu qua ở 1440 và 390 |
| product | Dashboard → My Tasks → Kanban → Backlog → tiến độ, 1440 EN sáng và 390 VI tối |
| product-board | Cột, WIP, preset, archive, deep link, xóa và chuyển board |
| gallery | 8 tổ hợp kích thước, ngôn ngữ, theme |
| board | Cài đặt, WIP, bulk, archive, xóa và mất quyền |

Registry IN_SYNC với 57 bản ghi evidence lệch fingerprint. Không xác nhận lại toàn bộ lịch sử, build, Orca hay migration. Kết quả trên là review bổ sung, không sửa code hoặc thay trạng thái nghiệm thu cũ.
