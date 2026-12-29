# Review sau khi chốt đợt 5

Owner đã chốt đợt 5. Review inline trên worktree 1882cb94, origin/develop 91d6d5c1 trong lúc Multiple Assignees đang triển khai. Kết quả là ảnh chụp tại thời điểm kiểm tra. Không xác nhận tính năng đang làm đã hoàn tất.

## Chuyển cho bên Multiple Assignees

**Gán hàng loạt để lại danh sách người phụ trách cũ.** [model.ts](../../../component-gallery/src/product/board-review/model.ts#L219) chỉ gán owner trong khi filter và My Tasks ưu tiên assigneeIds. Chạy từ docs/component-gallery.

```sh
node --input-type=module <<'JS'
import {initialTasks} from './src/fixtures.ts'
import {sampleWorkspaces} from './src/product/workspace/model.ts'
import {fixture,list,mutate} from './src/product/board-review/model.ts'
const s=fixture(sampleWorkspaces(),initialTasks,'2026-12-22')
Object.assign(s.tasks.find(t=>t.id==='T-201'),{owner:'TL',assigneeIds:['TL','XL']})
const n=mutate(s,'platform',{kind:'bulk',token:'review',ids:['T-201'],command:{kind:'assign',owner:'AL'}})
const t=n.tasks.find(t=>t.id==='T-201')
console.log(t.owner,t.assigneeIds,list(n,{boardId:'platform',criteria:{owner:'AL'}}).rows.some(t=>t.id==='T-201'))
JS
```

Thực tế AL, [TL, XL], false. Theo [contract](../../MULTI_ASSIGNEE_PROD_PROMPT.md), gán đơn AL phải đồng bộ thành [AL] và lọc AL thấy T-201. Kiểm tra cả bỏ gán, undo, My Tasks và export. Tại thời điểm đọc, [workload](../../../component-gallery/src/product/board-review/reports.ts#L114) cũng chỉ cộng cho owner. Đây là phát hiện đọc code, chưa thử UI workload. Bên đợt 6 không sửa các file này.

## Tái kiểm độc lập

Chạy từ root với Gallery trên 4180. Mỗi dòng dùng node với đường dẫn dưới đây.

| Script | Exit | Kết quả |
| --- | --- | --- |
| docs/component-gallery/tests/batch-5-model.mjs | 0 | 8/8, gồm đối chiếu PDF và CSV 45/46/120 task, bật và tắt archived |
| docs/component-gallery/tests/batch-5-product.mjs | 0 | Hành trình T-323 và 4 tổ hợp hiển thị |
| docs/component-gallery/tests/batch-4-e2e.mjs | 0 | Chuỗi tích hợp và 4 tổ hợp, chạy lại một lần |
| docs/product-registry/scripts/validate.mjs | 0 | 0 lỗi, 0 cảnh báo |
| docs/product-registry/scripts/test.mjs | 1 | Dòng 64, fingerprint đầu tiên lệch ở src/sections/TaskDetail.tsx |
| docs/product-registry/scripts/check-stale.mjs | 0 | NEEDS_REVERIFICATION, 24 đường dẫn preview thay đổi, 72 bản ghi evidence lệch fingerprint |

Chưa chạy lại build, Orca hay production. Giữ GAP-060 mở theo Registry. Không chỉnh metadata hoặc trạng thái chung trong khi tính năng mới đang sửa. [Prompt đợt 6](../../BATCH_6_PROMPT.md) tách phần triển khai độc lập và bước tích hợp.
