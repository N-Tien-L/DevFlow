# Review sau khi chốt đợt 4

Worktree tại 1882cb9, đối chiếu origin/develop 91d6d5c. Giữ mốc nghiệm thu mock. Ba việc chuyển sang [đợt 5](../../BATCH_5_PROMPT.md) theo thứ tự ưu tiên.

## 1. GAP-028 · PDF thiếu dòng từ task 46

[export.ts](../../../component-gallery/src/product/board-review/export.ts#L124) cắt ở 45 dòng và ghi số task còn lại. Production BoardPdfExporter.java dòng 251–252 lặp toàn bộ danh sách. Trong docs/component-gallery chạy lệnh sau.

```sh
node --input-type=module <<'JS'
import {initialTasks} from './src/fixtures.ts'
import {sampleWorkspaces} from './src/product/workspace/model.ts'
import {fixture} from './src/product/board-review/model.ts'
import {buildBoardPdf} from './src/product/board-review/export.ts'
const s=fixture(sampleWorkspaces(),initialTasks,'2026-12-22')
s.tasks=Array.from({length:46},(_,i)=>({...s.tasks[0],id:'T-'+(100+i),boardId:'platform',archived:false}))
const p=buildBoardPdf(s,'platform',false)
console.log(p.count,p.textPreview.split('\n').slice(-2),new TextDecoder().decode(p.bytes).includes('T-145'))
JS
```

Kết quả 46, dòng cuối có ID T-144 rồi “... (1 more tasks)”, thiếu T-145. Kiểm tra trên adapter hiện tại. Khi sửa, đọc nội dung từng trang PDF thực tế để đối chiếu đủ ID kể cả khi có nén. Kiểm tra riêng dấu tiếng Việt vì bản hiện tại chuyển sang ASCII.

## 2. Registry chưa đồng bộ

`node docs/product-registry/scripts/test.mjs` exit 1 tại [dòng 64](../../scripts/test.mjs#L64), fingerprint đầu tiên không khớp là src/product/contract.ts. check-stale báo 23 đường dẫn preview thay đổi, 59 bản ghi evidence stale, 0 đường dẫn production thay đổi. Báo cáo đợt 4 trước đó ghi 22 đường dẫn preview. Phân biệt cập nhật mốc mã nguồn và tái kiểm từng bằng chứng lịch sử.

## 3. E2E nhạy với thời gian đóng dialog

Từ docs/component-gallery/tests chạy các script batch-4 bằng Node qua stdin dạng module, đổi thư mục download sang thư mục tạm mới mỗi lần để tránh rmSync dữ liệu cũ. [E2E](../../../component-gallery/tests/batch-4-e2e.mjs#L110) hai lần exit 1 ở dòng 115 vì locator “Bộ lọc” khớp cả “Xóa bộ lọc” và “Lưu bộ lọc”. Một lần khác qua với logic cũ. Bản thử thay waitForTimeout(150) dòng 110 bằng await filterDlg.waitFor({state:"hidden"}) qua chuỗi và 4 tổ hợp giao diện, exit 0. Chưa sửa script trong repo.

## Các lượt đạt và giới hạn

- batch-4-model exit 0, 8/8. Kiểm tra riêng OVERDUE ngày 22/12/2026 cho T-201, T-204, T-181, T-208. Không còn T-165 và T-160.
- batch-4-product exit 0, Chromium 1440×900 và 390×844.
- [reports.ts](../../../component-gallery/src/product/board-review/reports.ts#L135) dùng cùng khoảng start đến due hoặc ngày mẫu cho cycle và lead. CFD là snapshot. Giữ giới hạn này khi diễn giải báo cáo. Không xác minh lại build, Orca, backend hay migration.
