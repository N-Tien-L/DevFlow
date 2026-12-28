# DevFlow · Review #151–#179 · 28/12/2026

Mốc kiểm tra 11 PR P0 là `f3c4b1d7` trên `origin/develop`. Các số PR là phạm vi chức năng được mở trong split stack. Một số lỗi nằm trong code dùng chung đã tồn tại trước PR.

## Kết luận cho người nhận bàn giao

**Đề nghị sửa trước release.** Ưu tiên H1 vì tệp đã xác nhận có thể đổi nội dung. Tiếp theo là H2, M1 và M2 của hàng đợi webhook. H3 và L1 có bằng chứng về hành vi, nhưng tiêu chí mong muốn cần quyết định sản phẩm. Không dùng việc cả sáu test đỏ để kết luận có sáu vi phạm đặc tả.

Nhóm A phát hiện **A-03** ở #165, cần ưu tiên kiểm tra trước release. Trên SHA gốc, **A-01** gồm hai khiếm khuyết UI khi W6 bị hoãn. #174 đã ẩn các thao tác này trong bản build split, xem A.5. **A-02** là khác biệt logout phù hợp với T-085. O1 là khoảng trống bằng chứng duyệt, O2 là giới hạn khôi phục. Không có thay đổi production trong báo cáo này.

| Tài liệu | Cách dùng |
|---|---|
| [Patch tái hiện](p0-review-tests.patch) | Chạy trên bản sao riêng. Chỉ sửa test, không áp dụng thẳng vào nhánh phát hành |
| [39 cặp kết quả HTTP](http.csv) | Đọc cùng A-02 và A.2. Cột code trống khi không có mã lỗi cấp cao nhất |
| [Nhật ký nhóm A](#nhật-ký-nhóm-a) | Bằng chứng UI, API, outage và khôi phục |

## Chạy lại sáu ca kiểm tra

Cần JDK 21 và Docker. Từ checkout chứa báo cáo này, tạo bản sao riêng của commit được review bằng các lệnh dưới đây. Patch chỉ thêm test và điều khiển thời điểm chuyển tiếp yêu cầu trong proxy MinIO của test. Các ca này dự kiến thất bại trên bản chưa sửa.

```bash
patch="$PWD/docs/reviews/2026-12-28-t085/p0-review-tests.patch"
review=$(mktemp -d)
git archive f3c4b1d725c297a6f5df2369f476fe1083aa117e | tar -x -C "$review"
cd "$review"
git apply --check "$patch" && git apply "$patch"
cd backend
./gradlew --max-workers=3 --continue \
  :service-board:test --tests '*BoardAttachmentSplitIntegrationTest.review*' \
  :gateway:test --tests '*GatewayStompRelayIntegrationTest.review*' \
  :service-notification:test --tests '*ChatWebhookDeliveryIntegrationTest.review*'
```

| PR | Test | Kết quả trên bản gốc | Điều kiện chấp nhận đề xuất |
|---|---|---|---|
| #164 | reviewParallelConfirm | HTTP 201 rồi 409 nhưng byte cuối của tệp tải xuống là 42 thay vì 0 | Chỉ lần xác nhận thắng mới quyết định nội dung. Mỗi lần copy dùng key riêng, DB lưu key thắng và dọn key thua |
| #172 | reviewDisabledDuringReadThenReenabled | Một POST sau khi tắt và bật lại trong lúc worker hỏi Auth/Board | Vô hiệu hóa cả claim chưa gửi và chặn retry cũ bằng phiên bản cấu hình |
| #172 | reviewRotation | Tin của URL A tới URL B | Xác định rõ chính sách đổi URL. Mặc định hủy tin thuộc phiên bản cũ để tránh chuyển dữ liệu sang người nhận mới |
| #172 | reviewExpiredProcessing | Job 25 giờ tuổi sau crash vẫn POST | Áp dụng giới hạn 24 giờ cho cả PROCESSING hết lease, giữ trạng thái unknown nếu đã đánh dấu posting |
| #172 | reviewQueueLimit | Hai giao dịch cùng thấy 499 và commit thành 501 | Tuần tự hóa theo destination trước khi đếm, kiểm tra lại trạng thái và phiên bản |
| #156 | reviewAbsentHeartbeat | Gateway trả CONNECTED khi thiếu heart-beat | Nếu bắt buộc heartbeat, từ chối ngay như khi nhận 0,0. Nếu hỗ trợ client không heartbeat, điều chỉnh timeout và tài liệu |

Các test chat dùng PostgreSQL, đồng hồ điều khiển được và ChatReceiver cục bộ. Các thay đổi cấu hình và trạng thái sau crash được mô phỏng tại DB. Ca giới hạn gọi queue bằng hai connection riêng. Ca STOMP dùng Gateway thật. Ca tệp dùng MinIO và proxy điều khiển thứ tự hai lần copy. Không có test nào gửi tin tới dịch vụ chat bên ngoài.

## Điểm cần đối chiếu trước khi phát hành

- O1 · [#151](https://github.com/N-Tien-L/DevFlow/pull/151) và [#152](https://github.com/N-Tien-L/DevFlow/pull/152). PR #151 yêu cầu chủ dự án phê duyệt trước khi merge. Task 14.1 được đánh dấu hoàn thành trong #152. Không thấy review hay comment trên #151, cần đối chiếu phê duyệt ngoài GitHub nếu có.
- O2 · #164. Theo [design.md dòng 347–352](https://github.com/N-Tien-L/DevFlow/blob/f3c4b1d7/openspec/changes/t-085-five-service-migration/design.md#L347-L352), restore hiện chưa bao gồm miniodata. Cần chứng minh khôi phục và đối soát các dòng READY với object trước khi dùng cho dữ liệu thật.
- #154, #157, #158, #161, #163, #166. Chưa xác nhận lỗi bổ sung trong luồng đã kiểm tra. Chưa chạy lại toàn bộ hành trình trình duyệt, mobile, SMTP và GitHub thật.

## Kết quả kiểm tra bản gốc

JDK 21, Gradle 8.14. Task verifyModuleBoundaries đạt. Gateway 553, Auth 145, Board 152, GitCI 95 và Notification 171, tổng 1.116 test đạt, 0 bỏ qua. Thêm 11 test edge và 51 test stack đạt. Sáu test bổ sung trong patch chạy riêng. Đây là bộ kiểm tra chọn lọc theo phạm vi P0.

## Sổ đối chiếu để review và sửa

Phạm vi gồm #151, #152, #154, #156, #157, #158, #161, #163, #164, #166 và #172. P0 chỉ thứ tự review. Mức độ dưới đây là đánh giá của reviewer. Không quy mọi lỗi cho tác giả PR mở route. Các dòng dẫn chiếu dùng [snapshot f3c4b1d7](https://github.com/N-Tien-L/DevFlow/tree/f3c4b1d7). Các kết quả sau này nên ghi thêm SHA và ngày riêng. Khi phản biện, phân biệt hành vi quan sát được, hợp đồng mong muốn và mức độ ảnh hưởng. Chỉ đóng lỗi sau khi chạy lại đúng ca kiểm tra và các luồng lân cận.

### H1 · #164 · Cao · Nội dung đính kèm sau xác nhận

[TaskAttachmentService 290–323](https://github.com/N-Tien-L/DevFlow/blob/f3c4b1d7/backend/board-impl/src/main/java/io/devflow/board/internal/TaskAttachmentService.java#L290-L323) copy trước khi khóa lại hàng. [S3ObjectStorageClient 204–219](https://github.com/N-Tien-L/DevFlow/blob/f3c4b1d7/backend/board-impl/src/main/java/io/devflow/board/internal/storage/S3ObjectStorageClient.java#L204-L219) kiểm tra ETag của nguồn, nhưng hai lần copy cùng trỏ vào một đích.

Ca kiểm tra giữ phản hồi copy A, thay nội dung staging trong hạn URL, để B kiểm tra nguồn rồi chỉ cho copy B đi tiếp sau khi A commit. A nhận 201, B nhận 409, GET trả byte cuối của B. Đã thấy kết quả này cả khi dùng độ trễ và khi điều phối bằng latch. Một lần dùng độ trễ cho thứ tự ngược, do đó patch dùng latch. Chưa chứng minh người ngoài có thể ghi tệp của người khác. Tác động đã chứng minh là request bị từ chối vẫn làm thay đổi tệp READY. Kiểm tra thêm retry, dọn key khi rollback, khi xóa đồng thời và khi worker khởi động lại. Không giữ khóa DB chờ S3.

### H2 · #172 · Cao · Tắt và bật lại khi đang xác minh

[ChatWebhookService 272–277](https://github.com/N-Tien-L/DevFlow/blob/f3c4b1d7/backend/notification-impl/src/main/java/io/devflow/notification/internal/ChatWebhookService.java#L272-L277) gọi [cancelPending 162–167](https://github.com/N-Tien-L/DevFlow/blob/f3c4b1d7/backend/notification-impl/src/main/java/io/devflow/notification/internal/ChatWebhookDeliveryStore.java#L162-L167). Bộ lọc chỉ chọn PENDING. Khi worker hỏi owner, job đã PROCESSING nhưng chưa POST. Test mô phỏng thao tác DB tắt, hủy PENDING rồi bật lại. Receiver vẫn nhận một POST. Test chưa chạy qua controller quản trị. Đối chiếu [yêu cầu hủy khi tắt webhook](https://github.com/N-Tien-L/DevFlow/blob/f3c4b1d7/openspec/specs/chat-webhook-alerts/spec.md#L151-L154). Cần phân biệt request đã ra khỏi process với claim chưa gửi. Kiểm tra thêm trường hợp worker retry sau khi admin tắt.

### H3 · #172 · Cao nếu người nhận thay đổi · URL được thay thế

[Queue 50–55](https://github.com/N-Tien-L/DevFlow/blob/f3c4b1d7/backend/notification-impl/src/main/java/io/devflow/notification/internal/ChatWebhookQueue.java#L50-L55) lưu payload đã render. [Sender 60–95](https://github.com/N-Tien-L/DevFlow/blob/f3c4b1d7/backend/notification-impl/src/main/java/io/devflow/notification/internal/ChatWebhookDeliverySender.java#L60-L95) lấy URL lúc gửi. Đổi ciphertext A sang B trong DB, cùng destination và platform. Receiver thấy đường dẫn B. Đây là quyết định sản phẩm còn mở. Nếu thay secret cho cùng channel phải giữ backlog, cần phân biệt với đổi người nhận hoặc platform. Không có bằng chứng lộ dữ liệu thật. Nên kiểm tra payload cũ không gửi sai định dạng khi đổi platform.

### M1 và M2 · #172 · Trung bình · Tuổi và số lượng

[OwnerStore 114–121](https://github.com/N-Tien-L/DevFlow/blob/f3c4b1d7/backend/notification-impl/src/main/java/io/devflow/notification/internal/ChatWebhookOwnerStore.java#L114-L121) kiểm tra created_at cho PENDING. PROCESSING hết lease với attempts=1 và chưa có posting vẫn được claim ở giờ 25. Mong đợi FAILED và không có POST. Kiểm tra sát mốc 24 giờ cùng trường hợp đã posting để tránh gửi lặp.

[OwnerStore 40–51](https://github.com/N-Tien-L/DevFlow/blob/f3c4b1d7/backend/notification-impl/src/main/java/io/devflow/notification/internal/ChatWebhookOwnerStore.java#L40-L51) đếm rồi chèn. Hai transaction không thấy insert chưa commit của nhau. Kết quả 501. Đây là test tại queue. Nếu cho rằng tầng transport đã serialize, cần chứng minh khóa bao phủ các aggregate khác nhau cùng destination. Kiểm tra cả trùng event ID và hai destination độc lập sau sửa.

### L1 · #156 · Thấp · Chính sách STOMP

[StompConnection 193–198](https://github.com/N-Tien-L/DevFlow/blob/f3c4b1d7/backend/gateway/src/main/java/io/devflow/split/ws/StompConnection.java#L193-L198) mặc định 0,0 nhưng chỉ từ chối khi có header. Test gốc từ chối 0,0. Test bổ sung nhận CONNECTED khi bỏ header. Hợp đồng có thể cho phép thiếu header, cần quyết định rõ và kiểm tra timeout của client im lặng. Không có bằng chứng vượt kiểm tra phiên.

## Nhật ký nhóm A

### A.1 · Phạm vi và cách đọc bằng chứng

- Cùng commit `f3c4b1d725c297a6f5df2369f476fe1083aa117e`, ngày 28/12/2026 giờ Việt Nam. Không áp dụng patch vào suite gốc. Số test P0 ở trên có giao với vòng này, không cộng dồn.
- Frontend Node 26.14.0, npm ci, npm run lint, npm test -- --maxWorkers=3, npm run build đều mã thoát 0. Vitest 111 file, 896 test. Vite cảnh báo có chunk trên 500 kB sau minify, chưa đo tác động tải trang. Python `python3 -m unittest discover -s scripts/split` đạt 102 test.
- [Bảng HTTP](http.csv) có 39 kết quả mỗi hệ thống. Gọi Monolith qua app.jar với PostgreSQL pgvector 17, Mailpit riêng, tắt storage. Gọi split qua Nginx HTTPS và Gateway, xác thực chứng chỉ thử nghiệm riêng. Tắt Turnstile và kiểm tra MX trong lab. Dùng email ngẫu nhiên thuộc fixture.devflow.local. Chỉ so sánh trạng thái HTTP và mã lỗi nghiệp vụ, không khẳng định mọi trường JSON khớp. Hai dòng reset-concurrent ghi theo chỉ số request, không phải thứ tự hoàn tất.
- Trình duyệt Orca từ chối chứng chỉ tự ký của lab với ERR_CERT_AUTHORITY_INVALID. Đã kiểm tra UI bằng Vite preview của bản build local ở loopback, proxy API và WS tới edge với CA của lab và Origin của edge. Không cài CA hệ thống. Bài này không xác nhận trình duyệt chấp nhận TLS, CSP hay widget Turnstile của image web. Gate A kiểm tra edge riêng.
- Docker hết dải cấp tự động. Lần chạy chuẩn dừng khi tạo network. Overlay IPAM bị verify_stack từ chối. Lab và Gate A kiểm tra config gốc rồi so sánh config thực thi để chỉ có IPAM của các mạng ngoài apps thay đổi. Gate A dùng các subnet từ 10.213.120.0/24 đến 10.213.126.0/24, lab tương tác dùng từ 10.213.110.0/24 đến 10.213.116.0/24 và apps 10.213.88.0/24. Đây là điều chỉnh môi trường, không phải xác nhận nguyên trạng script chạy được trên máy hết pool. Không dùng dữ liệu của stack demo.

### A-01 · Trung bình · UI xử lý nhầm ROUTE_CLOSED thành xóa thành công

1. Đăng nhập owner qua UI, mở workspace và bảng có task. Mở chi tiết task thử nghiệm, chọn Xóa công việc và xác nhận.
2. Nginx ghi DELETE /api/v1/tasks/{id} trả 404. Modal đóng. Task còn trong bảng. Đọc lại GET /api/v1/tasks/{id} trả 200. Không có bằng chứng mất dữ liệu.
3. [TaskDetailModal.tsx 870–884](https://github.com/N-Tien-L/DevFlow/blob/f3c4b1d7/frontend/src/components/board/TaskDetailModal.tsx#L870-L884) coi mọi 404 như đã xóa, dọn liên kết PR phía client và gọi onDeleted. [AppendixDRouteMatrix 87](https://github.com/N-Tien-L/DevFlow/blob/f3c4b1d7/backend/split/contract/io/devflow/split/contract/route/AppendixDRouteMatrix.java#L87) đóng DELETE có chủ đích. Phân biệt 404 route đóng với 404 tài nguyên đã mất. Đề xuất ẩn thao tác theo capability, giữ modal khi backend trả ROUTE_CLOSED và chỉ báo thành công cho 404 đúng nghĩa. Kiểm thử lại xóa đồng thời trên monolith để tránh regression.
4. Cùng nhóm W6, owner vẫn thấy link Nhật ký kiểm toán từ [WorkspaceSelectionPage.tsx 179](https://github.com/N-Tien-L/DevFlow/blob/f3c4b1d7/frontend/src/pages/WorkspaceSelectionPage.tsx#L179). Trang hiện “The requested route is not enabled on this deployment.” và nút Thử lại. GET /api/v1/audit-logs trả 404 ROUTE_CLOSED. Cần ẩn cả liên kết từ trang thành viên và settings khi chưa hỗ trợ. [Task 14.8.4](https://github.com/N-Tien-L/DevFlow/blob/f3c4b1d7/openspec/changes/t-085-five-service-migration/tasks.md#L147) đã dự kiến việc này. Ghi nhận một khoảng trống trước release, không quy lỗi mở API cho #152.

### A-02 · Đúng đặc tả T-085 · Logout khác nhau giữa hai runtime

Sau khi member bị xóa khỏi workspace, cả hai runtime đều từ chối danh sách board (403) và task (404). POST /auth/logout với refresh token của member trả 204 ở cả hai. Dùng access token của chính phiên vừa logout đọc GET /auth/me ngay và sau đó trước reset. Monolith trả 200 cả hai lần, split trả 401 AUTH_SESSION_REVOKED. Refresh bị từ chối 401 ở cả hai. Không suy rộng thành truy cập được workspace cũ.

[AuthService 499–513](https://github.com/N-Tien-L/DevFlow/blob/f3c4b1d7/backend/auth-impl/src/main/java/io/devflow/auth/internal/AuthService.java#L499-L513) thu hồi refresh family. [JwtAuthenticationFilter 80–97](https://github.com/N-Tien-L/DevFlow/blob/f3c4b1d7/backend/auth-impl/src/main/java/io/devflow/auth/internal/security/JwtAuthenticationFilter.java#L80-L97) so token version. [SplitAuthJdbcSessionVerifier 36–47](https://github.com/N-Tien-L/DevFlow/blob/f3c4b1d7/backend/service-auth/src/main/java/io/devflow/split/auth/SplitAuthJdbcSessionVerifier.java#L36-L47) kiểm tra thêm refresh family. [T-085, Revoke one family](https://github.com/N-Tien-L/DevFlow/blob/f3c4b1d7/openspec/changes/t-085-five-service-migration/specs/service-architecture/spec.md#L41-L58) yêu cầu split chặn ngay phiên đã logout dù JWT chưa hết hạn. [Spec nền](https://github.com/N-Tien-L/DevFlow/blob/f3c4b1d7/openspec/specs/session-tokens/spec.md#L130-L138) cho phép JWT đã phát còn hiệu lực với route thông thường khi thu hồi qua DELETE session. Hai endpoint có phạm vi khác nhau. Kết quả đủ để giữ nguyên hành vi split, chưa đủ để quy lỗi cho monolith.

### A.2 · Luồng đã đối chiếu

- Hai tài khoản thật trong mỗi lab. Đăng ký 201, lấy link Mailpit, verify 200, login 200, tạo workspace 201, outsider 403, mời và accept, member 200, tạo board, hai cột, task, chuyển task và đọc lại. Đổi vai trò bằng owner, dùng cùng phiên member tạo custom field khi ADMIN được 201, hạ xuống MEMBER nhận 403. Xóa member, kiểm tra lại, logout.
- Tạo hai phiên mới, forgot-password 202, đọc link Mailpit. Gửi đồng thời hai lần reset với cùng token và hai mật khẩu mới. Mỗi hệ thống đúng một 200 và một 400 RESET_TOKEN_INVALID. Cả hai phiên mất access và refresh. Mã 401 sau reset khác nhau, xem CSV.
- Orca đăng nhập, chọn workspace, xem board và task ở DONE. Tạo task thứ hai qua API trả 201, xuất hiện trong UI mà không reload. Đã mở dialog task và kiểm tra thao tác xóa ở A-01. Đây là một hành trình UI có trọng tâm, không bao phủ mọi trang hay mọi vai trò.

### A.3 · Gate A, restart và sự cô lập

Gate A đạt mã thoát 0 với điều chỉnh subnet nói trên. Script gốc ở `scripts/split/gate_a_smoke.sh`, gồm `edge_smoke.sh` và `gitci_smoke.sh`. Đã chạy bootstrap lặp, login/refresh, kiểm tra biên gateway và owner, email đăng ký và reset qua Mailpit, upload và tải qua URL ký, gián đoạn storage, kiểm tra thông báo và digest, webhook GitHub có chữ ký từ fixture và đổi secret. STOMP qua edge xác nhận hai client, cập nhật task, inbox, thu hồi một phiên không làm rơi phiên còn lại và hạ quyền thành viên đang kết nối. Board restart giữ PID các process còn lại. RabbitMQ và consumer được dừng và khởi động lại, kiểm tra replay, retry, quarantine, CI logs giả lập và AI deterministic. Webhook chat không có đường gửi ra internet. Chưa kiểm tra nhà cung cấp thật.

Trong lab riêng sau bài so sánh HTTP, lần lượt dừng đúng một container, gọi ba API bằng phiên owner còn hiệu lực, khởi động lại và chờ healthy trước vòng kế. Các cột dưới dùng GET /api/v1/auth/me, /api/v1/tasks/{id} và /api/v1/notifications.

| Service dừng | Hồ sơ | Task | Inbox | Sau khởi động |
|---|---:|---:|---:|---|
| AI | 200 | 200 | 200 | healthy |
| GitCI | 200 | 200 | 200 | healthy |
| Notification | 200 | 200 | 503 | healthy |
| Board | 200 | 503 | 200 | healthy |
| Auth | 503 | 503 | 503 | healthy |
| Sau phục hồi | 200 | 200 | 200 | đủ ba API |

503 của route mất owner là UPSTREAM_UNAVAILABLE. Task và inbox trả AUTH_DEPENDENCY_UNAVAILABLE khi mất Auth. Không thấy API trả dữ liệu được bảo vệ khi Auth ngừng hoạt động. Một lượt đọc cho từng ô, không suy ra SLA hay khả năng chịu tải.

### A.4 · Tệp và khôi phục

Tạo tệp thử 208 byte có chữ ký PNG, presign 200, upload, confirm 201, download 200. Dừng MinIO lab, mount volume nguồn chỉ đọc, sao sang volume tạm, khởi động lại nguồn. Chạy MinIO thứ hai từ volume bản sao với cùng khóa, dùng URL ký trong hạn và giữ Host gốc. So sánh đầy đủ 208 byte với tệp đầu vào đạt. Đã dọn instance và volume bản sao. Đây là phép thử sao chép vật lý khi storage dừng. [recovery.py 854–855](https://github.com/N-Tien-L/DevFlow/blob/f3c4b1d7/scripts/split/recovery.py#L854-L855) chưa hỗ trợ backup và restore overlay web. Không có bằng chứng khôi phục DB và bucket cùng thời điểm hay đối soát toàn bộ READY. O2 vẫn mở.

**Diễn tập phục hồi phần lõi đã đạt.** Chạy `bash scripts/split/recovery_rehearsal.sh` trên stack riêng không có overlay web. Bài thử tạo dữ liệu và sự kiện đang xử lý, ngắt một lần backup để kiểm tra mở lại quyền ghi, từ chối restore không an toàn, khôi phục sang project mới sau mất broker, đối soát và replay. Bước restore dữ liệu mất 29 giây. Toàn khoảng từ bắt đầu restore đến khi giao xong sự kiện bị mất là 113 giây trên máy này. Hai số đo có phần thời gian trùng nhau. Số hàng từng bảng, receipts, tổng outbox và ID inbox khớp. Sự kiện có nguồn được giao lại đúng một lần. Trường hợp cố ý xóa dòng nguồn GitCI phải xác nhận mất nguồn, giữ quarantine và audit. Script kết thúc RECOVERY REHEARSAL: PASS, exit 0, OFF_HOST_COPY=unverified. Không suy ra thời gian phục hồi production.

### A-03 · Cao trước phát hành · #165 ngoài P0 · Bulk MOVE có hai rule trả 503

[BoardAutomationSplitIntegrationTest 667–683](https://github.com/N-Tien-L/DevFlow/blob/f3c4b1d7/backend/service-board/src/test/java/io/devflow/split/BoardAutomationSplitIntegrationTest.java#L667-L683) tạo 50 task trong TODO. Rule thứ nhất gán người nhận khi chuyển sang cột review. Rule thứ hai bật ưu tiên HIGH sau khi gán. POST bulk-actions phải trả 200, succeededCount=50 và 100 execution SUCCEEDED. Test dùng Gateway, Board và PostgreSQL thật với Auth HTTP fixture cục bộ. SHA #165 là 3640c5ae. Lỗi phát hiện tại f3c4b1d7, chưa bisect nguyên nhân.

| Lượt | Kết quả | Bằng chứng |
|---|---|---|
| Suite P0 đầu tiên | Đạt | Bộ service-board 152/152 |
| Full check nhóm A, 3 Gradle worker | 503 PERMISSION_CHECK_UNAVAILABLE | Test dừng ở dòng 678, trước khi kiểm tra DB |
| 3 JVM test riêng, mỗi lần 1 worker | Cả 3 trả 503 UPSTREAM_UNAVAILABLE | Các suite khác và recovery vẫn chạy trên máy |
| Bản bổ sung truy vấn trạng thái, lần 1 | 503 PERMISSION_CHECK_UNAVAILABLE | Sau 3,5 giây, 50 TODO, 0 ở review, 0 execution |
| Cùng bản truy vấn, lần 2 | 200 trong 1.777 ms | 0 TODO, 50 ở review, 100 execution và test pass |

**Chạy lại từ backend của bản sao riêng**, giữ nguyên giới hạn thời gian. Để đọc trạng thái kể cả khi assertion HTTP thất bại, áp dụng thêm [bulk-state.patch](bulk-state.patch) từ thư mục gốc trước khi chạy. Patch thêm truy vấn trong finally, không thay đổi timeout của request hay tiêu chí pass. Đọc P0_POST_STATE trong XML của test.

```bash
./gradlew --no-build-cache --max-workers=1 :service-board:test \
  --tests '*BoardAutomationSplitIntegrationTest.theLargestBulkEditWithRulesFitsTheBudget' --rerun
```

**Diễn giải.** Một worker không đồng nghĩa với máy rảnh. Trong log của lượt riêng thứ ba, BoardWorkspaceWriteFence ghi BoardApiException, sau đó BoardAutomationEngine ghi FAILED với PERMISSION_CHECK_UNAVAILABLE. Có thể thời hạn xác thực hết trong lúc xử lý, cần log thời gian còn lại để kết luận. Hai mã lỗi trả từ các lớp khác nhau. Chưa chứng minh timeout là nguyên nhân duy nhất, cũng chưa thấy giao dịch commit một phần trong lượt 503 có đo DB. Đừng suy từ mã 503 rằng mọi lần retry đều an toàn.

**Đề nghị kiểm tra trước khi sửa.** Đo thời gian ở Gateway, trước và sau truy vấn thành viên, từng nhóm rule và trước commit. So sánh JVM mới khởi động với JVM đã chạy nhiều request. Xem [BoardOwnerAccess](https://github.com/N-Tien-L/DevFlow/blob/f3c4b1d7/backend/service-board/src/main/java/io/devflow/split/BoardOwnerAccess.java#L100-L148) và [BoardBulkActionService](https://github.com/N-Tien-L/DevFlow/blob/f3c4b1d7/backend/board-impl/src/main/java/io/devflow/board/internal/BoardBulkActionService.java#L113-L193). Khi từ chối, phải kiểm tra cả audit và outbox không bị ghi một phần. Không bỏ kiểm tra quyền để đạt thời gian. Bổ sung ca đồng thời thu hồi quyền. Chỉ đóng khi có kết quả lặp lại ở tải đại diện và đối soát trạng thái sau lỗi.

### A.5 · Đối chiếu sau khi #174 merge

Trong lúc thử nghiệm, [#174, 5f117902](https://github.com/N-Tien-L/DevFlow/pull/174) đã thêm VITE_SPLIT_STACK=true vào Dockerfile.split và [feature flags](https://github.com/N-Tien-L/DevFlow/blob/5f117902/frontend/src/config/features.ts) để ẩn xóa task, liên kết và route audit cùng các hành động W6. **A-01 đã được xử lý ở cấp hiển thị khi build đúng cấu hình.** Không cần thêm bộ cờ thứ hai. Kiểm tra riêng bản này có 910 test Vitest đạt trong 111 file, 12 test edge đạt, build với cờ split và site key thử nghiệm đạt. Không cộng các số này với kết quả gốc. Chưa chạy lại hành trình trình duyệt trên image #174. Khi dùng Vite cục bộ với gateway split phải bật cờ lúc build. [TaskDetailModal 878](https://github.com/N-Tien-L/DevFlow/blob/5f117902/frontend/src/components/board/TaskDetailModal.tsx#L878) vẫn coi mọi 404 là đã xóa nếu nút hiện do build sai hoặc SPA cũ. Nên có test riêng cho ROUTE_CLOSED, tách khỏi trường hợp task thực sự đã bị xóa.

### A.6 · Kết quả Gradle, phạm vi lặp và mức tin cậy

JDK 21, Gradle wrapper của repo. Build splitBootJars và app:bootJar thành công. Lượt đầu bị gián đoạn trước khi ghi exit code của check và recovery, không tính kết quả chưa hoàn tất. Đã dọn project thử nghiệm cũ và chạy lại từ đầu bài phục hồi. Tất cả số backend dưới đây lấy từ XML test của build gốc, không áp dụng patch. `openspec validate t-085-five-service-migration --strict` và `:verifyModuleBoundaries` đạt.

| Lệnh trong backend | Tổng | Đạt | Lỗi | Bỏ qua | Mã thoát |
|---|---:|---:|---:|---:|---:|
| `./gradlew --max-workers=3 check --continue` | 4.424 | 4.422 | 1 | 1 | 1 |
| `./gradlew check --max-workers=1 --continue` | 4.424 | 4.423 | 0 | 1 | 0 |

Đây là hai trạng thái của cùng inventory, có dùng kết quả UP-TO-DATE. Lượt ba worker thực thi 4/70 task Gradle, chạy app, service-board, service-notification và boundary check. Lượt cuối thực thi 2/70 task, gồm boundary check và đủ 152 test service-board. Lần này bulk MOVE mất 1.656 ms. **A-03 chưa đóng.** Tránh gán nguyên nhân cho số worker chỉ dựa trên hai lượt chạy. Mức tải máy, thứ tự test, dữ liệu và JVM khởi động lạnh đều cần kiểm soát khi đánh giá lại.

Trong đó app 1.047 (một test opt-in), common 16, ai-api 26, ai-impl 972, auth-impl 320, board-impl 196, gitci-impl 273, notification-impl 406, gateway 553, service-ai 52, service-auth 145, service-board 152, service-gitci 95 và service-notification 171. Các module API khác báo NO-SOURCE.

**Ca opt-in GitCI.** [CiWorkflowWebhookHttpIntegrationTest 390–426](https://github.com/N-Tien-L/DevFlow/blob/f3c4b1d7/backend/app/src/test/java/io/devflow/gitci/internal/CiWorkflowWebhookHttpIntegrationTest.java#L390-L426) yêu cầu biến môi trường riêng. Chạy độc lập trên bản trích xuất cùng SHA, GitHub giả lập trễ 700 ms. Ngân sách ACK p95 là 1.000 ms. Test kiểm tra 1.000 phản hồi 204, đủ 1.000 bản ghi ở từng bảng failure, receipt và outbox, tất cả đã publish.

```bash
DEVFLOW_T025_LOAD_TEST=true ./gradlew --max-workers=1 :app:test \
  --tests '*CiWorkflowWebhookHttpIntegrationTest.sustainsOneHundredCompletedFailuresPerMinuteForTenMinutesWithSlowGitHub' --rerun
```

**Kết quả opt-in đạt**, 1 test, không bỏ qua, exit 0. ACK p95 đo được **51 ms** cho 1.000 delivery trong 10 phút. Thời gian Gradle 10 phút 20 giây. Ca này bù đúng test bỏ qua trong bảng, không tăng số test duy nhất. Đây là phép đo riêng của Monolith với stub, không dùng làm p95 của split hay thời gian xử lý toàn bộ sự kiện.

## Bàn giao cho Claude

1. Chốt H1 và H2 bằng test trước khi sửa, ưu tiên bảo toàn nội dung đã xác nhận và hủy đúng tin chưa gửi. Kiểm tra M1, M2 trong cùng vòng webhook. H3 cần quyết định khi người nhận thay đổi. L1 cần phân biệt client bỏ header và client gửi 0,0.
2. Với A-03, giữ kết quả đỏ lẫn xanh khi đánh giá. Bắt đầu bằng test có sẵn, sau đó mới thêm patch chụp trạng thái DB. Ghi lại SHA, tải máy, kết quả từng lần, HTTP code, thời lượng, trạng thái task, execution, audit và outbox. Phân biệt tình huống Auth từ chối thật với hết thời hạn.
3. A-01 cần kiểm tra browser trên bản build split #174 trước khi đóng. A-02 không cần sửa split. O1 cần bằng chứng duyệt ngoài GitHub nếu có. O2 cần quy trình khôi phục chung DB và tệp.
4. Mỗi phản biện nên dẫn đặc tả áp dụng, bằng chứng ủng hộ hoặc bác bỏ, giới hạn của test và điều kiện đóng. Ghi theo SHA mới, không ghi đè dữ liệu nền ở trên.

Giới hạn cuối vòng A gồm phạm vi browser chọn lọc, 39 cặp kết quả thay vì mọi endpoint, chưa diễn tập phục hồi đồng bộ DB và object hay bản sao ngoài máy. Chưa chạy mobile, staging, OAuth nhà cung cấp, SMTP bên ngoài, Turnstile thật, dịch vụ AI hoặc chat thật. Kết quả này chưa đủ để duyệt phát hành.

## Nhóm B — OAuth GitHub thật và chuỗi CI trên web

Ngày 28-12-2026, [5f117902 (#174)](https://github.com/N-Tien-L/DevFlow/commit/5f117902f1e562f019462b86193c7cdb49953216). Đây là lần đo riêng sau vòng A. Chưa đủ bằng chứng đóng [Gate B, mục 8.4](https://github.com/N-Tien-L/DevFlow/blob/5f117902/openspec/changes/t-085-five-service-migration/tasks.md#L76). Không có lỗi sản phẩm mới được xác nhận trong phạm vi này. Giữ nguyên các phát hiện P0 và A.

### B-01 — GitHub OAuth trên web

- Dựng từ git archive của SHA trên. JDK 21, `./gradlew --max-workers=3 :splitBootJars :verifyModuleBoundaries` exit 0. Dùng Compose split và web trong project riêng với PostgreSQL mới, build frontend split, mạng riêng và cổng HTTPS 443 chỉ trên loopback. Đặt origin Auth và Gateway trùng origin đã đăng ký, trình duyệt ánh xạ riêng tên miền đó về loopback và tin CA lab. Bật OAuth, mount client secret cho Auth. Đây chưa phải xác minh DNS, CA công cộng hay cấu hình staging.
- Dùng bootstrap LOCAL_ISOLATED với hai provider ID riêng, owner liên kết sẵn với tài khoản test. Mở login bằng Chromium với profile riêng, bấm Continue with GitHub. Đòi callback thật `GET /api/v1/auth/oauth/github/callback` 302, `POST /api/v1/auth/oauth/exchange` 200, `GET /api/v1/auth/me` 200 và trang account hiển thị đúng handle đã liên kết. Đăng xuất, mở lại account và kiểm tra chuyển về login. GitHub đã có phiên, chưa thử nhập mật khẩu mới, 2FA, từ chối cấp quyền, link hay unlink.
- Sáu lần khởi chạy trình duyệt. Năm lần hoàn tất callback, exchange và kiểm tra tài khoản. Bốn lần đi đến hết kiểm tra logout. Một lần dừng thủ công sau kiểm tra account do kịch bản tìm chuông ở trang account, đã chuyển sang board theo `frontend/src/components/layout/BoardTopBar.tsx:325`. Một lần khác báo Error ở /login trước khi thấy callback, chưa có mã lỗi đủ để quy nguyên nhân. Hai lần cuối liên tiếp qua toàn bộ chuỗi có đọc inbox. Nếu tái diễn, thu trạng thái HTTP của bước bắt đầu OAuth, loại lỗi điều hướng và thời điểm chuyển trang. Không lưu URL truy vấn, cookie, code hay token.

### B-02 — Từ task đến một thông báo CI sau khi nhận trùng

1. Từ phiên OAuth, tạo task trong cột TODO của board fixture, gán cho owner qua POST /api/v1/columns/{id}/tasks, nhận 201. Dùng fixture GitCI, cách tạo chữ ký và mẫu payload trong [gitci_smoke.sh](https://github.com/N-Tien-L/DevFlow/blob/5f117902/scripts/split/gitci_smoke.sh#L14-L31). Mount thư mục log giả lập chỉ đọc cho GitCI. Gửi qua HTTPS vào /api/v1/gitci/webhook/github với repositoryId, qua Nginx và gateway.
2. Gửi push nhắc đúng mã task, nhận 204 và thấy đúng một board_audit_events có cause GIT cho task. Tạo log theo [mẫu failure](https://github.com/N-Tien-L/DevFlow/blob/5f117902/scripts/split/gitci_smoke.sh#L61-L70) có AssertionFailedError và mật khẩu giả. Gửi workflow_run completed/failure cho cùng SHA, run 5001 attempt 1 hai lần với cùng delivery ID và chữ ký. Cả hai trả 204. Đây là gửi trùng ở đầu vào, chưa phải replay từ hàng đợi lỗi.
3. Đợi xử lý bất đồng bộ. GitCI có một ci_failures READY, giữ tên lỗi và loại giá trị mật khẩu giả khỏi snippet. AI có một ai_ci_summaries nguồn FALLBACK. Notification có đúng một ci.task_failed cho task và owner, một người nhận. So sánh summary_markdown và content bằng cmp trên kết quả hai truy vấn psql -At, trùng từng byte. Có một task.status_changed riêng, không tính vào thông báo CI.
4. Đăng nhập lại, vào /boards/{id}, mở #notification-bell-button và tìm đúng toàn văn đã lưu trong #notification-dropdown. Đòi đúng một phần tử và không có giá trị mật khẩu giả, reload rồi kiểm tra lại. Hai lượt trình duyệt độc lập đều đạt, tổng cộng bốn lần đối chiếu. Kiểm lại DB cuối cùng vẫn một thông báo CI. Bài này kiểm tra refetch, chưa đo cập nhật trực tiếp khi đang mở trang.

**Phần còn thiếu.** GitHub chỉ tham gia thật ở bước OAuth. Webhook do lab ký, log cục bộ, AI deterministic, một assignee. Cần thử repo sandbox với Actions và webhook thật, provider AI được phép tính phí, Expo đúng revision và thiết bị, TLS/WSS ngoài lab, đối chiếu nhiều người nhận và replay trên hai client. SMTP ngoài, Turnstile với key thật và chat thật chưa chạy. Không suy ra đã sẵn sàng phát hành từ kết quả trên.

### B-03 — Mobile giữ nút “Xem thẻ” sau khi API trả 404 (mức trung bình)

Repo [DevFlow-mobile tại a73cba4](https://github.com/lvXuankg/DevFlow-mobile/tree/a73cba4fc02879c7db70348cd43bddab0f17057e), ngày 28-12-2026. Phát hiện trong client mobile độc lập, chưa có cơ sở quy cho PR backend. Lỗi được xác nhận ở test component với API mock. Chưa thử trên thiết bị. Không có bằng chứng rằng người dùng đọc được thẻ đã mất quyền.

**Tái hiện.** Ở inbox, nhận cảnh báo rủi ro cho task chưa nằm trong danh sách của mình. Mở chi tiết ngay khi truy vấn task đang chờ. Sau đó trả TASK_NOT_FOUND (404). Theo [test M-006](https://github.com/lvXuankg/DevFlow-mobile/blob/a73cba4/__tests__/m006-inbox.test.tsx#L497-L517), chỉ còn nội dung cảnh báo và phải ẩn hành động xem thẻ. Thực tế testID triage-risk-modal-view-task vẫn hiện. Dùng [patch test](mobile-inbox-404.patch) trên bản sao sạch của repo mobile, sau npm ci. Thay biến PATCH bằng đường dẫn tuyệt đối của file patch.

```sh
git apply --check "$PATCH" && git apply "$PATCH"
npm test -- --runInBand --forceExit __tests__/m006-inbox.test.tsx -t 'shows only the alert'
```

**Bằng chứng và đối chứng.** Test gốc thất bại lần đầu trong toàn suite (607/608), tiến trình Jest chưa tự thoát sau khi in kết quả, đã dừng thủ công. Hai lần chạy riêng file gốc đạt 14/14, chạy lại cả suite đạt 608/608 với --forceExit. Khi giữ Promise tới sau thao tác mở, hai lượt trên file test tạm và một lượt áp patch đúng file gốc đều thất bại cùng assertion toBeNull. Khi chuyển khối act trả lỗi lên trước fireEvent.press, test qua. Khoảng đợi 100 ms trong patch giúp render kết quả, thứ tự do Promise điều khiển. --forceExit không xác nhận đã dọn hết tài nguyên.

**Nguyên nhân và đề xuất.** [TriageInboxScreen](https://github.com/lvXuankg/DevFlow-mobile/blob/a73cba4/src/components/inbox/triage-inbox-screen.tsx#L430-L444) giữ refId đến khi isError. Dòng 1031 chụp primaryRisk vào state lúc bấm. Dòng 1307 tiếp tục truyền object cũ cho sheet dù danh sách đã tính lại. [Sheet dòng 214](https://github.com/lvXuankg/DevFlow-mobile/blob/a73cba4/src/components/inbox/ai-risk-diagnosis-sheet.tsx#L214-L228) dựa vào taskId để hiện nút. Nên lưu khóa của cảnh báo được chọn và lấy trạng thái mới nhất theo đúng khóa đó, tránh chuyển nhầm sang cảnh báo đầu khi danh sách đổi thứ tự. Kiểm tra cả trường hợp 404 trước và sau thao tác, success đến muộn, hai cảnh báo đổi thứ tự và đóng rồi mở lại. Giữ nội dung cảnh báo khi task biến mất.

**Các kiểm tra khác.** Node 26.14.0, npm ci --ignore-scripts, typecheck đạt, lint không lỗi và có một cảnh báo. Expo export --platform android --max-workers 2 thành công, có bundle Hermes. Chưa build APK, cài đặt, cold start hay kiểm tra inbox với backend thật trên điện thoại. Phía dịch vụ ngoài mới xác nhận kết nối STARTTLS và chứng chỉ SMTP, đọc metadata model Gemini thành công. Chưa xác nhận SMTP AUTH, thư đến, sinh AI thật hay gửi Discord. Sandbox private đã tạo, chưa chạy workflow hay nhận delivery GitHub thật.

### B-04 — Kiểm tra riêng các dịch vụ ngoài và Android, 28-12-2026

- GitHub trả 200 cho metadata repo private và danh sách Actions runs (0 run). Quyền Actions và Metadata chỉ đọc, giới hạn một repo sandbox. Webhook tạm gửi ping thật qua Cloudflare Tunnel tới bộ nhận riêng trên loopback, xác minh chữ ký trên raw body và trả 204. GitHub báo delivery thành công. Đã xóa webhook tạm và đóng tunnel. Chưa chạy workflow thật hay chuyển ping qua GitCI.
- Discord trả 200 khi POST trực tiếp với wait=true, channel_id khớp kênh thử. Đây là kiểm tra phía nhà cung cấp, chưa đo worker, retry hoặc phân quyền DevFlow.
- Android Emulator 37.3.10, AVD DevFlow_QA, Android 15 API 35 x86_64, boot hoàn tất sau 25.346 giây theo log, adb trả sys.boot_completed=1. Đã dừng AVD. Chưa cài ứng dụng hay thử đăng nhập mobile.
- Brevo kết nối STARTTLS được nhưng SMTP AUTH trả 525 Unauthorized IP. Chưa có thư được chấp nhận. Cần cho phép IP nguồn rồi kiểm tra lại xác thực và thư đến. Chưa thể kết luận key đúng hay sai.

### B-05 — 28-12-2026, chạy thật qua GitHub Actions, Gemini, Discord và hai client

Cập nhật B-04 sau khi chủ tài khoản cho phép IP Brevo. Để đối chiếu B-01/B-02, giữ backend và web tại [5f117902](https://github.com/N-Tien-L/DevFlow/commit/5f117902f1e562f019462b86193c7cdb49953216), mobile [a73cba4](https://github.com/lvXuankg/DevFlow-mobile/commit/a73cba4fc02879c7db70348cd43bddab0f17057e). Không suy rộng sang HEAD mới. JDK 21, :splitBootJars và :verifyModuleBoundaries exit 0. Dựng Compose riêng, PostgreSQL mới, user owner và board fixture. Tắt Turnstile trong lab. Chỉ công khai POST đúng đường dẫn webhook và đúng repositoryId qua tunnel tạm. Dịch vụ xác minh chữ ký GitHub.

| Bước | Dữ liệu quan sát |
|---|---|
| Brevo | SMTP STARTTLS 587, AUTH 235, máy chủ chấp nhận một thư thử. Auth đọc mật khẩu từ file, POST /auth/register trả 201 và VerificationEmailSender ghi đã gửi thư xác minh. Chưa đọc hộp thư, bấm link hoặc kiểm tra spam. Không kiểm tra SMTP digest của Notification. |
| Chuẩn bị | Login owner 200. Tạo T-002 gán owner 201. Kết nối repo 201. Tạo Discord destination chỉ nhận CI_FAILURE 201, POST test trả 200, success=true, outcome=sent. |
| GitHub | [Run 52219444647](https://github.com/TN-Lam/devflow-t085-sandbox/actions/runs/52219444647), commit ddbab51, attempt 1. Workflow cố ý in AssertionFailedError, expected 42 but got 41 trong DemoTest rồi exit 1. PAT đọc được job failure. Ping 200, push 204, ba workflow_run requested/in_progress/completed đều 204. |
| Xử lý | Một Board audit cause GIT. GitCI có một failure READY, snippet 474 ký tự chứa AssertionFailedError. Job AI đúng provider_run_id và attempt, COMPLETE, read_attempts=1. Một summary nguồn LLM với Gemini, chứa DemoTest, AssertionFailedError, 42 và 41. read_attempts không đo số lần tính phí. |
| Thông báo | Một ci.task_failed, content khớp nguyên văn 299 ký tự summary_markdown sau khi bỏ khoảng trắng hai đầu. Một task.status_changed riêng. Discord có đúng một delivery SENT, outcome sent, attempts=1. Chưa xác minh nội dung bằng mắt ở Discord. |
| Web | Chromium dùng phiên lấy từ login API, bỏ qua lỗi cert lab. Mở board và chuông, so đúng toàn văn một phần tử trước và sau reload. |
| Android | AVD API 35, Expo Go 58.0.7, Metro trỏ về proxy HTTP loopback qua adb reverse. Đăng nhập bằng UI, login, workspaces, tasks, notifications và clusters trả 200. Mở lại ứng dụng sau force-stop, vào Hộp thư. UIAutomator đọc được toàn văn 299 ký tự trên một thẻ. Phát hiện B-06 bên dưới. |
| Gửi lại | Dùng Redeliver của GitHub cho workflow_run.completed. Proxy ghi nhận workflow_run thứ tư 204. Sau refetch vẫn một failure, một summary, một thông báo CI và một delivery Discord với một attempt. Web vẫn một kết quả, mobile vẫn hai thẻ. Đây là gửi lại từ GitHub, chưa replay từ quarantine nội bộ. |

**Chi tiết để dựng lại.** Dùng compose.split.yml, web và github-logs overlay với mạng riêng. Bật egress cho GitCI, AI và chat, đặt key qua file, tắt deterministic fixture. File credentials GitCI rỗng làm service dừng ở [GitHubActionsLogs.properties](https://github.com/N-Tien-L/DevFlow/blob/5f117902/backend/gitci-impl/src/main/java/io/devflow/gitci/internal/GitHubActionsLogs.java#L75-L102). Lab khởi động bằng một dòng tạm cho UUID không sử dụng, sau khi connect thay bằng dòng đúng UUID DevFlow, ID GitHub và token Actions read rồi restart GitCI trước khi nhận ping. Có thể khởi động không bật github-logs, connect trước rồi thêm overlay. Không gửi dữ liệu ngoài repo QA. Đã xóa webhook GitHub tạm, đóng tunnel, proxy, Metro, emulator và xóa stack cùng volumes của lần chạy. Workflow cố ý lỗi vẫn ở repo sandbox và chạy khi push.

### B-06 — Android đếm một lần chạy CI thành hai thẻ (cao, chặn mục 8.4)

**Bằng chứng.** Một workflow, một attempt, một task, một người nhận. Trong Hộp thư, “Kiểm thử lỗi” hiển thị 2. Hai phần tử triage-ci-card có cùng run 52219444647. Đã tách hậu tố ID từ cây UI và so với PostgreSQL. ID thứ nhất bằng notifications.id của ci.task_failed, ID thứ hai bằng ci_failure_clusters.id. Modal đầu gắn T-002 và có bản tóm tắt. Modal thứ hai hiện CI failure, run #52219444647 · attempt 1 · SEED. Hiện tượng có trước redelivery và vẫn còn sau kéo để làm mới. Chưa có bằng chứng backend phát hai thông báo CI.

**Đường code.** [TriageInboxScreen dòng 463–552](https://github.com/lvXuankg/DevFlow-mobile/blob/a73cba4/src/components/inbox/triage-inbox-screen.tsx#L463-L552) đưa cả thông báo và cluster vào ciItems. Hai khóa notif:<id> và cluster:<id> không thể trùng. Dòng 646 đếm ciItems.length, dòng 1081 hiển thị ba phần tử đầu. Cùng lần chạy có thể chiếm hai vị trí. Cần kiểm tra riêng khi task đã có run mới hơn vì nhánh thông báo lấy runId từ summary hiện tại theo task.

**Phản biện và tiêu chí đóng.** Nhóm lỗi có thể là đối tượng riêng hữu ích. Tuy nhiên cùng run được tính hai lần trong cùng danh sách, một thẻ thiếu summary, trái [mục 8.4](https://github.com/N-Tien-L/DevFlow/blob/5f117902/openspec/changes/t-085-five-service-migration/tasks.md#L76). Có thể tách nhóm lỗi sang khu vực riêng hoặc kết hợp chi tiết cluster với thông báo khi xác định được cùng workspace, repository, run và attempt. Nếu DTO thiếu định danh ổn định, làm rõ contract trước khi gộp. Tránh gộp theo tiêu đề hoặc chỉ theo task. Bổ sung test component với cả hai nguồn, từng nguồn riêng, hai attempt, hai repo, cluster chứa nhiều run, cả hai thứ tự tải, reload và redelivery. Kiểm tra lại Android và web cùng một summary và một mục cho một lần chạy.

**Kết luận.** Gate B chưa đạt. Ngoài B-06, Expo Go không thay thế bản build ứng dụng độc lập. Proxy mobile chỉ chuyển HTTP, UI báo đang kết nối lại, chưa xác minh WSS/STOMP, push thiết bị, TLS công cộng, nhiều người nhận, video dự phòng hoặc staging. B-03 và các phát hiện trước vẫn mở.

### B-07 — 28-12-2026, thư thật từ Auth qua Brevo đến Gmail và link trên web

Tiếp tục trên backend/web 5f117902 và mobile a73cba4 để so với B-05. Compose tách biệt với DB mới. Không dùng lại dữ liệu người dùng từ lần trước. Auth kết nối Brevo qua STARTTLS, secret đọc từ file. Tắt Turnstile trong luồng thư để kiểm tra riêng vòng đời token. B-08 kiểm tra Turnstile độc lập.

Gmail IMAP qua TLS, chọn INBOX và thư rác ở chế độ chỉ đọc. Lấy UIDNEXT trước từng yêu cầu, lọc theo người gửi và người nhận, dùng BODY.PEEK, chỉ chấp nhận một URL duy nhất khớp origin lab và route mong đợi. Đo từ lúc gửi HTTP đến khi đọc được thư, gồm cả thời gian polling và mạng IMAP. Đây là bốn mẫu riêng lẻ, không phải SLA của Brevo.

| Yêu cầu | HTTP | Phát hiện trong Inbox | Kết quả |
|---|---:|---:|---|
| register | 201 | 12,8 s | Có link verify-email. Login trước xác minh trả 403 EMAIL_NOT_VERIFIED. |
| resend-verification | 202 | 9,4 s | Token mới khác token đầu. Link đầu bị từ chối 400 VERIFICATION_TOKEN_INVALID. |
| forgot-password lần 1 | 202 | 9,2 s | Link reset-password hợp lệ. Có thêm thư thông báo mật khẩu thay đổi, xác nhận theo subject và thời gian nhận. |
| forgot-password lần 2 | 202 | 7,0 s | Một token còn hiệu lực được điều chỉnh thời gian trong DB riêng, sau đó nhận 410 RESET_TOKEN_EXPIRED. |

- Chromium mở URL xác minh thứ hai và URL reset thứ nhất trích trực tiếp từ MIME qua IMAP. Hai trang đều gỡ query khỏi thanh địa chỉ trước khi nhập mật khẩu. Form xác minh có một trường mật khẩu, form reset có hai. Hai POST do browser gửi đều 200. Thử lại chính hai token qua API lần lượt trả 400 VERIFICATION_TOKEN_INVALID và 400 RESET_TOKEN_INVALID. Không dùng fallback API thay cho hai lần submit thành công.
- Đăng nhập hai lần sau xác minh. Cả hai access token gọi me được 200 trước reset. Sau reset, cả hai trả 401 AUTH_SESSION_REVOKED và cả hai refresh trả 401 INVALID_TOKEN. Login với mật khẩu cũ trả 401 INVALID_CREDENTIALS, mật khẩu mới trả 200.
- Giới hạn kiểm tra hết hạn. Chỉ đổi created_at và expires_at của đúng một PASSWORD_RESET chưa dùng trong DB lab, lần lượt về 31 phút và 1 phút trước hiện tại. Không chờ 30 phút thật và chưa thử hết hạn link xác minh 24 giờ. Browser chấp nhận cert lab. Không kiểm tra giao diện Gmail, độ trễ hàng loạt hoặc SMTP digest của Notification.

### B-08 — Turnstile thật trên web và thu hồi quyền khi có hai người nhận

**Turnstile.** Build frontend split với site key thật, bật Turnstile trong Auth và mount secret tương ứng. Web chạy tại localhost qua proxy local chuyển API về HTTPS edge và đặt Origin của edge. Với cùng tài khoản fixture, hai POST login thiếu token hoặc token giả đều trả 400 BOT_CHALLENGE_FAILED. Đăng nhập qua form trên trình duyệt với widget Cloudflare thật trả 200, GET workspaces 200 và hiển thị workspace của owner. Chưa xác minh widget mobile, hostname staging, OAuth hay luồng email khi Turnstile bật cùng lúc.

**Quyền truy cập.** Tắt lại Turnstile và đăng nhập ba fixture độc lập. Outsider đọc board list nhận 403. Thêm membership MEMBER trực tiếp trong DB Auth lab, cùng phiên đọc được 200. Owner tạo một task với hai assignee qua API, nhận 201. DB có hai TASK_ASSIGNED. Hai người nhận thấy task trong inbox, owner không nhận. Thành viên A đánh dấu đã đọc thông báo của B nhận 404.

Owner xóa B qua DELETE members, nhận 204. Dùng ngay access token của B, workspace boards trả 403, task trả 404, me vẫn 200. Inbox 200 nhưng không còn task hoặc notification ID đó. PATCH read bằng ID cũ trả 404. A vẫn đọc được task 200 và thấy thông báo trong inbox. Phép thử này kiểm tra phân phối TASK_ASSIGNED, không chứng minh phân phối CI cho nhiều người hoặc luồng mời tham gia.

### B-09 — Android kết nối lại nhưng thiếu thông báo phát sinh lúc mất WebSocket (High, tái hiện 2/2)

**Điều kiện.** Expo Go 58 trên AVD Android 15. HTTP vẫn hoạt động trong khi ngắt riêng socket. adb reverse tới relay loopback, relay nối TLS tới Nginx /ws và giữ nguyên Origin từ Android. Lần đầu upgrade 403 vì origin của relay chưa được cho phép. Chỉ ở lab, thêm chính xác origin đó bên cạnh origin web vào DEVFLOW_ALLOWED_ORIGINS theo [GatewayStompHandshakePolicy](https://github.com/N-Tien-L/DevFlow/blob/5f117902/backend/gateway/src/main/java/io/devflow/split/ws/GatewayStompHandshakePolicy.java#L62-L64). Sau đó upgrade 101 và số chưa đọc tăng trực tiếp khi gán T-003. Lỗi bên dưới xảy ra sau khi đã giải quyết cấu hình origin.

| Bước tái hiện | Quan sát |
|---|---|
| 1. Owner mở Hộp thư, member gán T-003 cho owner khi online | Số chưa đọc tăng từ 0 lên 1. |
| 2. Đóng socket đang hoạt động, chặn tạm upgrade, gán T-004 rồi cho phép kết nối lại | Banner đang kết nối lại xuất hiện, rồi biến mất. Upgrade 101 sau khoảng 6,5 s kể từ lúc cắt. Số vẫn là 1. |
| 3. Gán T-005 khi socket đã phục hồi | Android tăng từ 1 lên 2, API unread-count trả 3. Có nhận sự kiện mới nhưng thiếu sự kiện trong khoảng gián đoạn. Kéo làm mới đưa số về 3. |
| 4. Lặp lại với T-006 lúc mất socket | Upgrade 101 sau khoảng 6,7 s. API trả 4, Android vẫn 3 sau hơn 15 s kể từ upgrade. Kéo làm mới đưa số về 4. |

Proxy không thấy GET notifications hoặc unread-count mới khi kết nối lại ở cả hai vòng. Số lượt GET unread-count chỉ tăng từ 1 lên 2 rồi 3 sau hai lần kéo làm mới. Dữ liệu vẫn có trên server. Chưa quan sát thấy mất bản ghi vĩnh viễn.

**Đường code để phản biện.** [handleConnect](https://github.com/lvXuankg/DevFlow-mobile/blob/a73cba4/src/lib/stomp-client.ts#L517-L538) chuyển trạng thái online và đăng ký lại channel. [Root hosts](https://github.com/lvXuankg/DevFlow-mobile/blob/a73cba4/src/components/shell/root-hosts.tsx#L58-L104) chỉ refetch query đang error trong nhánh phục hồi, trong khi cache inbox cũ vẫn có thể ở success. [notifications-realtime](https://github.com/lvXuankg/DevFlow-mobile/blob/a73cba4/src/lib/notifications-realtime.ts#L275-L281) cộng một vào số đang cache khi có sự kiện mới. Đây là giả thuyết giải thích, chưa xác định duy nhất vị trí cần sửa.

**Đề xuất kiểm thử khi sửa.** Sau khi đăng ký lại, đồng bộ danh sách và số chưa đọc theo phiên hiện tại kể cả khi HTTP chưa từng lỗi. Kiểm tra race giữa phản hồi GET và frame mới, frame trùng, mất kết nối lặp lại, đăng xuất hoặc bị xóa khỏi workspace trong lúc ngắt. Đòi số và ID đúng sau reconnect mà không cần kéo làm mới, không nhân đôi và không đưa dữ liệu phiên cũ vào phiên mới.

**Giới hạn.** Từng thấy một lỗi khởi động Expo Go liên quan EventEmitter undefined, hết sau force-stop và mở lại. Chưa tái hiện độc lập nên chưa quy cho ứng dụng. Đoạn Android tới relay dùng WS local, đoạn relay tới edge dùng TLS. Chưa xác nhận WSS trực tiếp từ APK, push qua FCM, build độc lập, thiết bị thật, staging hay video dự phòng. B-03, B-06 và B-09 còn mở. Gate B chưa đạt.

## Nhóm P1 — 28-12-2026

**Phạm vi.** Để tránh bỏ sót, vòng này lấy cả 12 PR còn lại trong #151–#173 sau khi trừ 11 PR P0. Bản tích hợp là [454dac80, sau #173](https://github.com/N-Tien-L/DevFlow/commit/454dac80). #173 được kiểm tra tại đây vì chưa có trong bản B-05. Không gán mọi hành vi quan sát được cho PR mở route. Đối chứng chọn lọc với Board [f5c2b5b5, sau #179](https://github.com/N-Tien-L/DevFlow/commit/f5c2b5b5). Không có thay đổi source sản phẩm trong lần kiểm thử này.

**Môi trường.** git archive, JDK 21, PostgreSQL, Redis, RabbitMQ, Mailpit, sáu tiến trình Java và Nginx TLS trên loopback. Tách tên project, cổng, subnet và volume. Cấu hình lab tắt Turnstile, không gọi AI trả phí. Đăng nhập owner, member và outsider của fixture LOCAL_ISOLATED qua Auth. HTTP dùng CA lab và đúng Origin. Script tạm bỏ bước verify_stack cho overlay lab, nên không dùng kết quả này thay cho kiểm tra cấu hình triển khai. Khi login bị 429 do nhiều lần khởi tạo phiên, chờ cửa sổ giới hạn rồi chạy lại. Mọi kết quả bên dưới đều lấy từ lần chạy xong.

### Đối chiếu theo PR

| PR | Kiểm thử thực tế và kết quả |
|---|---|
| #153 | Tạo label và link BLOCKS trả 201. Tạo cạnh ngược trả 422 TASK_DEPENDENCY_CYCLE. Archive thiếu If-Match trả 428, đúng ETag trả 200 và lặp lại 200. |
| #155 | Tạo custom field, checklist item và filter preset USER đều 201. Member đọc danh sách 200 nhưng không thấy ID preset riêng của owner. Template, sprint, backlog có trong BoardSplitHttpIntegrationTest. |
| #159 | Member đọc progress, workload, CFD, lead time và xuất CSV/PDF đều 200. Outsider thử cả sáu đều 404. CSV đọc bằng utf-8-sig và csv.reader, giữ nguyên tiếng Việt, dấu phẩy, ngoặc kép và thêm dấu nháy đơn trước =1+2. PDF có header %PDF-, chưa so bố cục bằng mắt. |
| #160 | Member tạo lịch DAILY trả 403 RECURRING_TASK_FORBIDDEN, owner 201. Cùng Idempotency-Key và payload lưu board từ draft lần lượt 201 và 200. Đổi tên nhưng giữ key trả 409 IDEMPOTENCY_KEY_CONFLICT, DB chỉ có một board tương ứng. |
| #162 | Bình luận 201, outsider đọc 404. Member đăng ký watcher 201. Kiểm tra tiếp mention và digest trong #168. Reaction có trong suite Board. |
| #165 | Ba lô MOVE, mỗi lô 50 task, hai rule liên tiếp. Cả ba trả 200, từng lô có 50 task đúng đích, đủ người nhận và mức HIGH, 100 execution SUCCEEDED. Xem P1-02. |
| #167 | POST /ai/board-drafts trả 200 khi không có provider key. Kiểm tra phân quyền, timeout và ngân sách qua AiSplitHttpIntegrationTest. Không thử chất lượng nội dung LLM tại vòng này. |
| #168 | Member bật email MENTION tức thời, COMMENT hằng ngày. Sau khi owner mention, thư Mailpit chứa đúng ID task và tiêu đề Comment mention, không chứa chuỗi đánh dấu trong comment. Bình luận thường tiếp theo làm digest preview của watcher bằng 1, tác giả bằng 0. Chưa đợi lịch gửi digest thật. |
| #169 | GitCI đọc log fixture theo repo/run/attempt/sha. Trạng thái READY, giữ AssertionFailedError và loại giá trị mật khẩu giả. Không dùng log GitHub thật trong vòng này. Kiểm tra thêm đường chuyển thẻ tại P1-01. |
| #170 | Task trống trả 400 AI_SUMMARY_NO_INPUT, outsider trả 403 WORKSPACE_ACCESS_DENIED. Task có một bình luận trả 200, includedCommentCount=1 và nhãn offline mode. |
| #171 | Một task gán cho owner và member. Sau push có chữ ký, gửi cùng workflow_run.completed hai lần với cùng delivery ID, run 5001 attempt 1, cả hai trả 204. DB có một summary FALLBACK, hai ci.task_failed cho hai recipient riêng, cả hai chứa AssertionFailedError. Đây là quan sát DB, chưa đối chiếu UI nhiều người với provider thật. |
| #173 | Chạy scripts/smoke/realtime-probe.mjs qua WSS với chat=true, chatOffline=true. 11 kiểm tra đạt gồm CONNECT hai người, phát thay đổi board, inbox một lần, chat CHUNK → END có nhãn offline, logout đóng đúng socket và giữ phiên kia. |

### P1-01 — Trùng thứ tự thẻ khi Git chuyển task, đã có bản sửa ở #178

**Mức độ lịch sử Medium.** Cột TODO có Moved ở 0 và Left ở 1. Cột IN_PROGRESS có Existing ở 0. Tạo kết nối GitCI, gửi ping có chữ ký nhận 200 rồi push có commit message `fix <taskKey>` nhận 204. Đọc DB sau 4 giây trên từng board mới.

| Bản Board | Existing ở IN_PROGRESS | Moved ở IN_PROGRESS | Left ở TODO |
|---|---:|---:|---:|
| 454dac80 | 0 | 0 | 1 |
| f5c2b5b5 | 0 | 1 | 0 |

Đối chứng chỉ thay image Board, giữ nguyên gateway và bốn service còn lại ở 454dac80. [Consumer cũ](https://github.com/N-Tien-L/DevFlow/blob/454dac80/backend/service-board/src/main/java/io/devflow/split/board/BoardGitEventConsumer.java#L332-L335) giữ vị trí cũ. [#178](https://github.com/N-Tien-L/DevFlow/pull/178) chuyển đến cuối và đánh lại thứ tự. Không cần sửa lại trường hợp này trên bản đã có #178. Dữ liệu cũ có thứ tự trùng chưa được kiểm tra trên toàn bộ board. Không kết luận #169 đã tạo lỗi.

### P1-02 — Kiểm tra lại A-03, chưa đủ bằng chứng đóng

Mô phỏng theLargestBulkEditWithRulesFitsTheBudget trong BoardAutomationSplitIntegrationTest. Tạo board, cột TODO và IN_REVIEW, rule TASK_MOVED_TO_COLUMN → ASSIGN_USER, TASK_ASSIGNED → SET_PRIORITY HIGH qua API. Chèn 50 task có position 0–49 bằng SQL như fixture gốc. Member POST bulk-actions qua HTTPS. Sau mỗi lần chờ 4 giây và đối chiếu tasks, task_assignees, board_automation_executions. Dùng board mới cho mỗi lô.

| Phép đo | Thời gian |
|---|---|
| HTTPS 454dac80, ba lô | 1.178 ms, 914 ms, 665 ms |
| JUnit 454dac80 | 1.069 ms |
| JUnit f5c2b5b5 | 1.547 ms |

Từng lô đều đạt, không có 503 ở các lần này. A-03 đã ghi nhận 503 dưới tải trước đó. Chưa tái tạo được chính xác tải và thời điểm chờ của lần lỗi. Không tăng timeout chỉ dựa vào năm lần đạt. Khi tái hiện, tách thời gian chờ Auth, write fence và transaction, kiểm tra lại trạng thái sau phản hồi lỗi.

### P1-03 — Phạm vi nhận câu trả lời chat ở #173, cần phân biệt tài khoản và phiên

[GatewayChatIntegrationTest dòng 115](https://github.com/N-Tien-L/DevFlow/blob/454dac80/backend/gateway/src/test/java/io/devflow/split/GatewayChatIntegrationTest.java#L115) và [AiChatSplitIntegrationTest dòng 152](https://github.com/N-Tien-L/DevFlow/blob/454dac80/backend/service-ai/src/test/java/io/devflow/split/AiChatSplitIntegrationTest.java#L152) cùng kiểm tra hai kết nối của một tài khoản đã subscribe chat. Cả hai nhận câu trả lời dù chỉ một bên hỏi. Tài khoản khác và kết nối chỉ subscribe notification không nhận. Hai suite đều đạt 15/15.

Đây là hành vi có test bảo vệ. Không kết luận đã lộ dữ liệu giữa hai người dùng. Khi đối chiếu [yêu cầu cách ly phiên](https://github.com/N-Tien-L/DevFlow/blob/454dac80/openspec/changes/t-085-five-service-migration/specs/realtime-gateway/spec.md#L22-L38), cần ghi rõ đơn vị nhận là tài khoản hay riêng phiên khởi tạo. Nếu đòi cô lập từng thiết bị, bổ sung kiểm thử bằng hai phiên đăng nhập độc lập của cùng tài khoản, kiểm tra cả nội dung, lỗi và quyền hủy.

### Bằng chứng chạy P1

- [Kết quả từng suite JUnit](p1-junit.csv) tổng hợp từ XML sau chạy. Cột seconds là thời lượng suite, các suite có thể chạy song song. Tách SHA đối chứng khỏi bản tích hợp.
- 454dac80 dùng JDK 21. `:splitBootJars :verifyModuleBoundaries` đạt. Gradle chạy test với `--continue --rerun-tasks`. Lượt đầu dùng hai worker Gradle, bị ngắt khi GitCI và gateway đang chạy. Chỉ tính XML hoàn tất của service-ai, service-board và service-notification. Chạy lại service-gitci, gateway, service-auth, board-impl, ai-impl, gitci-impl và notification-impl với ba worker Gradle. Không tính các file nhị phân dở dang. Đây là các module chọn theo phạm vi PR, không phải full check monolith.
- f5c2b5b5 chạy riêng BoardGitEventConsumerIntegrationTest, BoardGitEventHintsTest và theLargestBulkEditWithRulesFitsTheBudget, đạt 10/10 cùng kiểm tra module boundaries.
- 454dac80 chạy `python3 -m unittest discover -s scripts/split` đạt 103/103, `openspec validate --all --strict` đạt 46/46. Frontend chạy npm ci, lint, build với VITE_SPLIT_STACK=true và Vitest với maxWorkers=3, đạt 911/911 trên 111 file. Log có cảnh báo React act và kích thước chunk Vite. Không tính build là kiểm thử browser.
- Tổng JUnit tại `454dac80` đạt **3.052/3.052** trong 252 suite của 10 module. Ba module hoàn tất ở lượt đầu có 390 test và bảy module chạy lại có 2.662 test. Không có test lỗi hoặc bị bỏ qua trong các XML đã tính. 10 test đối chứng ở `f5c2b5b5` được tính riêng.

**Kết luận P1.** Trong phạm vi đã chạy, chưa xác nhận lỗi mới nào còn mở. Nếu triển khai từ bản sau #173, cần bảo đảm có bản sửa #178 và kiểm tra lại thứ tự ở cả hai cột khi Git chuyển thẻ. Giữ A-03 mở vì ba lượt bulk thành công chưa loại trừ lỗi 503 gián đoạn. Kết quả P1 không thay đổi trạng thái các mục còn mở từ P0, A và B.

## Review code từng PR P1 — 28-12-2026

**Đề nghị sửa trước khi phát hành.** Review sau vòng test xanh ở trên phát hiện ba lỗi còn mở. Ưu tiên R1 vì một nhóm lịch lỗi có thể chặn workspace khác. R2 ảnh hưởng client dùng lại mã hội thoại. R3 làm sai thời điểm retry khi GitHub giới hạn lưu lượng. Kết luận này cập nhật kết luận P1 phía trên. Không đóng A-03 hay các mục P0, A, B.

**Cách kiểm tra.** Đối chiếu 12 squash commit với từng commit cha, lấy diff riêng theo đường dẫn, kiểm tra nội dung khớp Git gốc trên 317 lượt đường dẫn (tính cả hai đầu đổi tên FakeSmtpServer ở #168). Đọc theo luồng từ route tới owner, transaction, hàng đợi, client và các assertion liên quan. Không có thay đổi SQL migration trong 12 diff. Kiểm tra tích hợp tại [454dac80](https://github.com/N-Tien-L/DevFlow/commit/454dac80) và đối chứng tại [f5c2b5b5](https://github.com/N-Tien-L/DevFlow/commit/f5c2b5b5), đầu origin/develop sau fetch. Không build riêng cả 12 mốc. Mức độ dưới đây là đánh giá tác động của reviewer, độc lập với nhóm ưu tiên PR.

### R1 · Cao · #160 và #165 · Lịch lỗi có thể chặn lịch của workspace khác vô thời hạn

- **Cơ chế.** [BoardRecurringTaskScheduler.java dòng 127–165](https://github.com/N-Tien-L/DevFlow/blob/454dac80/backend/board-impl/src/main/java/io/devflow/board/internal/BoardRecurringTaskScheduler.java#L127-L165) đặt lại cursor ở đầu mỗi tick, quét nhiều nhất 100 lịch và tạo tối đa 25 task. [Nhánh lỗi trước transaction dòng 173–187](https://github.com/N-Tien-L/DevFlow/blob/454dac80/backend/board-impl/src/main/java/io/devflow/board/internal/BoardRecurringTaskScheduler.java#L173-L187) ghi skipped_unavailable, giữ nguyên ngày đến hạn. Nếu 100 lịch đầu đều gặp tình trạng đó thì lần tiếp theo lại chọn đúng 100 lịch cũ. Keyset pagination chỉ đảm bảo tiến lên trong cùng một tick.
- **Quy trách nhiệm.** Giới hạn quét và cursor cục bộ đã có trước #160. #160 thêm nhánh chờ quyết định từ Auth rồi bỏ lượt khi không lấy được câu trả lời. #165 mở rộng [BoardJobAccess.java dòng 93–119](https://github.com/N-Tien-L/DevFlow/blob/454dac80/backend/service-board/src/main/java/io/devflow/split/BoardJobAccess.java#L93-L119) sang tất cả người nhận trong rule ASSIGN_USER bật trên board, hỏi tuần tự trong tổng 5 giây. [Test sẵn có](https://github.com/N-Tien-L/DevFlow/blob/454dac80/backend/service-board/src/test/java/io/devflow/split/BoardAutomationSplitIntegrationTest.java#L563-L582) đã chứng minh từng câu trả lời đúng hạn vẫn có thể vượt tổng ngân sách. Đây là một cách phát sinh bỏ lượt khác, chưa đo xác suất ngoài thực tế.
- **Tái hiện.** Test healthyScheduleBeyondScanWindow dùng PostgreSQL, tạo 4 board × 25 lịch đến hạn cách đây 2 giờ ở workspace A, dưới trần 30/board. Chỉ giả lập Auth không trả lời cho người tạo đó. Một lịch hợp lệ ở workspace B đến hạn cách đây 1 giờ. Sau 2 tick số task của B vẫn là 0. Vô hiệu hóa riêng 100 lịch A thì tick tiếp theo tạo đúng 1 task B. Test gốc chỉ có một lịch không được trả lời nên vẫn tới lượt lịch khỏe.
- **Đề xuất và điều kiện đóng.** Tách thời điểm thử lại khỏi next_run_at của nghiệp vụ, hoặc duy trì cursor có cơ chế quay vòng qua các tick. Giữ khóa chống tạo trùng theo slot. Kiểm tra 99/100/101 lịch lỗi, phục hồi Auth, hai scheduler đồng thời và restart. B phải có tiến triển hữu hạn ngay khi A vẫn lỗi, A không mất slot hoặc sinh trùng khi hoạt động lại. Chỉ tăng trần quét sẽ dời điểm nghẽn.

### R2 · Trung bình · #173 · END đang chờ Auth có thể kết thúc nhầm câu trả lời thay thế

- **Hợp đồng.** [Thiết kế realtime dòng 222–232](https://github.com/N-Tien-L/DevFlow/blob/454dac80/openspec/changes/t-085-five-service-migration/design.md#L222-L232) quy định frame của stream đã bị thay thế nhận 410. [Test hiện có](https://github.com/N-Tien-L/DevFlow/blob/454dac80/backend/gateway/src/test/java/io/devflow/split/GatewayChatIntegrationTest.java#L246-L259) gửi frame cũ sau khi đã thay xong.
- **Khoảng đua.** [ChatStreams.receive và settle](https://github.com/N-Tien-L/DevFlow/blob/454dac80/backend/gateway/src/main/java/io/devflow/split/ws/ChatStreams.java#L170-L215) kiểm tra stream dưới khóa rồi nhả khóa để deliver. Trong lúc Auth đang kiểm tra socket, [start dòng 96–110](https://github.com/N-Tien-L/DevFlow/blob/454dac80/backend/gateway/src/main/java/io/devflow/split/ws/ChatStreams.java#L96-L110) có thể gỡ stream cũ. [StompConnection.deliver dòng 358–395](https://github.com/N-Tien-L/DevFlow/blob/454dac80/backend/gateway/src/main/java/io/devflow/split/ws/StompConnection.java#L358-L395) chỉ kiểm lại subscription trước enqueue. Với END cũ, settle còn đặt complete và trả 204.
- **Tái hiện.** replacementDuringDelivery giữ phản hồi Auth cho END của stream A, gửi câu hỏi B cùng user và conversationId, đợi AI nhận B rồi nhả Auth. Cả hai relay nhận 204. Socket thấy END seq=0 của A trước CHUNK "new" của B. [applyFrame](https://github.com/N-Tien-L/DevFlow/blob/454dac80/frontend/src/components/chat/chatStream.ts#L89-L109) có thể kết thúc một stream mới ở seq=0. [ChatPanel dòng 145](https://github.com/N-Tien-L/DevFlow/blob/454dac80/frontend/src/components/ChatPanel.tsx#L145) tạo ID mới mỗi lần gửi nên luồng web thông thường tránh điều kiện này. Không có bằng chứng lẫn dữ liệu giữa tài khoản. Khác P1-03 về nhiều phiên cùng user.
- **Đề xuất và điều kiện đóng.** Đồng bộ thao tác thay thế với bước kiểm tra phiên bản stream và enqueue cuối cùng, không giữ khóa toàn cục trong lúc gọi Auth. Chỉ sửa HTTP status sau khi đã enqueue vẫn để lọt frame. Test thêm CHUNK, ERROR, END, cancel, hai socket. Sau khi B được chấp nhận, A không được enqueue mới và B phải hoàn tất bình thường.

### R3 · Trung bình · #169 · GitCI tính Retry-After từ trước khi nhận phản hồi

- **Cơ chế.** [GitHubActionsReadClient dòng 260–283](https://github.com/N-Tien-L/DevFlow/blob/454dac80/backend/gitci-impl/src/main/java/io/devflow/gitci/internal/GitHubActionsReadClient.java#L260-L283) lấy khoảng chờ khi nhận 429. [Worker dòng 128–154](https://github.com/N-Tien-L/DevFlow/blob/454dac80/backend/service-gitci/src/main/java/io/devflow/split/gitci/GitCiLogFetchAndOutboxWorker.java#L128-L154) truyền now lúc nhận job vào [recordJobFailure dòng 383–406](https://github.com/N-Tien-L/DevFlow/blob/454dac80/backend/service-gitci/src/main/java/io/devflow/split/gitci/GitCiLogFetchAndOutboxWorker.java#L383-L406). Công thức cộng vào mốc cũ đã tồn tại, #169 nối thời gian chờ thực từ GitHub vào công thức này. [Monolith dòng 267–273](https://github.com/N-Tien-L/DevFlow/blob/454dac80/backend/gitci-impl/src/main/java/io/devflow/gitci/internal/CiLogFetchWorker.java#L267-L273) dùng thời điểm transaction ghi kết quả.
- **Tái hiện.** throttleDelayStartsAtResponse dùng StubGitHub chờ khoảng 500 ms rồi trả 429 với Retry-After bằng 120 giây. Đọc next_attempt_at trong PostgreSQL, so với lúc stub bắt đầu gửi phản hồi. Mốc đủ điều kiện chạy lại đến sớm hơn yêu cầu. Chưa quan sát request ra GitHub thật, lần polling tiếp theo có thể che sai lệch này.
- **Đề xuất và điều kiện đóng.** Lấy thời gian qua Clock sau I/O hoặc lưu mốc tuyệt đối được phép retry, giữ backoff lớn hơn nếu cần. Test phản hồi chậm, Retry-After dạng giây và ngày, X-RateLimit-Reset, breaker mở và claim cũ. Với khoảng chờ trong giới hạn chính sách, next_attempt_at phải không sớm hơn lúc nhận phản hồi cộng thời gian chờ.

### Kết luận riêng từng PR

Các liên kết dưới đây trỏ tới đúng diff đã review. “Chưa thấy lỗi mới” chỉ áp dụng cho các nhánh đã đối chiếu. Các test đã chạy ở phần P1 trước được dùng lại làm bằng chứng, không cộng thêm vào lượt chạy mới.

| PR và commit | Luồng đã rà và bằng chứng | Kết luận và điểm cần giữ khi sửa |
|---|---|---|
| [#153 · e3505cbc](https://github.com/N-Tien-L/DevFlow/commit/e3505cbc) | AuthMembershipReads → quyết định role → BoardOwnerAccess. Đối chiếu role không nhận diện được, workspace từ sprint/attachment, tên thành viên theo lô 100, nhãn, liên kết có hướng và archive với ETag. | Chưa thấy lỗi mới. Test đổi role giữa các request và từ chối liên kết tạo chu trình phù hợp logic. Việc lọc Content-Disposition tại gateway không giải quyết H1 về nội dung tệp. |
| [#155 · d56c0b1f](https://github.com/N-Tien-L/DevFlow/commit/d56c0b1f) | So route matrix với đăng ký controller cho field, preset riêng/chung, template, checklist, sprint, backlog và schedule. Kiểm tra thứ tự resolve sprint trước task, kiểm tra assignee khi tạo từ template và giới hạn theo board. | Ở mốc này test template chỉ đòi task.created. #160 đổi hợp đồng để người được giao khác tác giả còn nhận task.assigned. Giữ cả hai assertion ở bản tích hợp. Chưa thấy thiếu event này sau #160. |
| [#159 · b4dfaee5](https://github.com/N-Tien-L/DevFlow/commit/b4dfaee5) | BoardExportPermit giới hạn theo actor và dùng semaphore cục bộ. Kiểm tra nhả permit khi lỗi, xác thực lại sau chờ và trước trả file, SQL ước lượng dung lượng, CSV hai lượt UTF-8 BOM, công thức và báo cáo có task mở lại. | Chưa thấy lỗi mới. Giới hạn 36 triệu là ước lượng trước render. Không suy ra giới hạn heap hay giới hạn đồng thời toàn cụm từ test một tiến trình. |
| [#160 · 3674c42f](https://github.com/N-Tien-L/DevFlow/commit/3674c42f) | BoardJobAccess lấy quyết định ngoài transaction, xóa ThreadLocal trong finally. Đối chiếu khóa slot, lịch mất assignee, draft receipt khi hai request cùng key và restart. | **R1 cần sửa.** Dedupe theo slot và idempotency của draft không đảm bảo scheduler quét đến lịch khỏe. |
| [#162 · cbf937d4](https://github.com/N-Tien-L/DevFlow/commit/cbf937d4) | BoardTaskOutbox → TaskAlertPayloads → NotificationSplitConsumer. Kiểm tra mention ưu tiên hơn comment, hợp nhất watcher và assignee, loại actor, đọc lại thành viên và excerpt, bỏ comment đã xóa. Test reaction lặp và thiếu câu trả lời trong batch. | Chưa thấy lỗi mới. Người nhận mention lấy từ event còn excerpt đọc ở thời điểm xử lý. Nên giữ ca edit/xóa trong lúc event chờ để chốt kỳ vọng nội dung. |
| [#165 · 3640c5ae](https://github.com/N-Tien-L/DevFlow/commit/3640c5ae) | BoardGitRules ghép receipt, move và rule trong transaction. TaskEventPublisher khử trùng theo task và assignee trong transaction. So cách xử lý thiếu quyết định ở request tương tác và job, kiểm tra chặn cycle, giới hạn độ sâu và bulk. | **Liên quan R1.** Thiếu dữ liệu của rule có thể hoãn cả lịch. Giữ A-03 mở riêng. P1-01 đã có đối chứng sau #178, không quy lỗi vị trí cho engine chỉ vì rule chạy sau move. |
| [#167 · d5a29f0d](https://github.com/N-Tien-L/DevFlow/commit/d5a29f0d) | Kiểm tra giới hạn body AI 64 KiB, ngân sách gateway 60 giây, proxy/client 65 giây, AiCallBudget theo lần gọi và hạn chót, lỗi kết nối so với timeout chờ kết quả, kiểm tra lại quyền trước trả lời và ngữ cảnh tiêu đề tùy chọn. | Chưa thấy lỗi mới. Không đồng nhất fallback khi thiếu backlog với kết quả có đủ dữ liệu. Vòng review này không gọi thêm mô hình trả phí. |
| [#168 · 9e3942f3](https://github.com/N-Tien-L/DevFlow/commit/9e3942f3) | Inbox và email intent dùng cùng connection. Kiểm tra khóa preference, mute, cutoff digest, preflight theo trang, claim và lease trước SMTP, hoàn lượt thử khi owner lỗi hoặc breaker mở, STARTTLS khi có credential. | Chưa thấy lỗi mới. Ghi intent nguyên tử không đảm bảo SMTP nhận đúng một lần nếu worker chết sau gửi và trước finish. Chưa mô phỏng crash tại điểm đó. |
| [#169 · e8647ae1](https://github.com/N-Tien-L/DevFlow/commit/e8647ae1) | GitHubActionsReadClient → GitHubActionsLogs → worker. Kiểm tra trạng thái 403/404/429, trần kích thước log, disconnect trong lúc fetch, chữ ký cluster và thứ tự khóa delivery trước event khi requeue. | **R3 cần sửa.** Test cũ về 404 và breaker chưa kiểm tra mốc bắt đầu Retry-After. Đánh giá độc lập với các lỗi hàng đợi P0. |
| [#170 · ca14f642](https://github.com/N-Tien-L/DevFlow/commit/ca14f642) | Đối chiếu task home, workspace, trạng thái archive, thread tối đa 200 comment, attempt gắn task, summary theo workspace và pipeline. Project query từ chối đếm thiếu trên 2.000 task. Nếu hết lượt kiểm chứng NLI thì từ chối trả lời. | Chưa thấy lỗi mới. Giữ phân biệt giữa summary được thiếu dữ liệu Git và suggested fix cần dữ liệu CI. |
| [#171 · 75bbb8ff](https://github.com/N-Tien-L/DevFlow/commit/75bbb8ff) | AiTaskEvents xử lý chuyển vào/ra DONE theo thứ tự transport. Kiểm tra claim token, lease, excerpt hết hạn, kiểm tra lại quyền đọc sau provider, tách NoSummary và UNCERTAIN, replay và lựa chọn của operator. | Chưa thấy lỗi mới. GatewaySummaryProvider.reconcile trả rỗng. Job không rõ đã tính phí cần quyết định của operator. Không coi việc có vòng reconciliation là bảo đảm tự khôi phục. |
| [#173 · 454dac80](https://github.com/N-Tien-L/DevFlow/commit/454dac80) | Đọc từ STOMP SEND đến AiChatEndpoint, relay, kiểm tra sequence, hủy, thay thế, timeout, nhiều socket và reducer frontend. So thời điểm kiểm tra stream với lúc đưa frame vào hàng đợi socket. | **R2 cần sửa.** Giữ cả test từ chối frame đến muộn và test mới cho frame đã bắt đầu deliver. Không gộp với quyết định sản phẩm ở P1-03. |

### Tái chạy và kiểm chứng

[Patch ba regression test](p1-repro.patch) chỉ thêm test, không đổi mã sản phẩm. Chạy với JDK 21 và Docker cho Testcontainers từ thư mục gốc repo đang chứa báo cáo. Mỗi SHA dùng bản giải nén sạch. Bỏ --offline nếu máy chưa có cache Gradle. Dự kiến Gradle trả mã 1 trước sửa do đúng ba assertion mới đỏ.

```bash
patch_file="$PWD/docs/reviews/2026-12-28-t085/p1-repro.patch"
for sha in 454dac80 f5c2b5b5; do
  lab=$(mktemp -d)
  git archive "$sha" backend | tar -x -C "$lab" || exit 1
  (
    cd "$lab" && git apply --check "$patch_file" && git apply "$patch_file" && cd backend || exit 2
    ./gradlew --offline --max-workers=3 --continue :verifyModuleBoundaries \
      :service-board:test --tests '*BoardRecurringSplitIntegrationTest.healthyScheduleBeyondScanWindow' \
      --tests '*BoardRecurringSplitIntegrationTest.oneUnansweredScheduleDoesNotStopOthersAndLeavesNoDecisionBehind' \
      :service-gitci:test --tests '*GitCiSplitHttpIntegrationTest.throttleDelayStartsAtResponse' \
      --tests '*GitCiSplitHttpIntegrationTest.countsOnlyRequestsThatGitHubAnsweredAndWaitsAsLongAsTheMonolith' \
      :gateway:test --tests '*GatewayChatIntegrationTest.replacementDuringDelivery' \
      --tests '*GatewayChatIntegrationTest.aNewQuestionInTheSameConversationReplacesTheAnswer'
  )
  echo "$sha exit=$? XML under $lab/backend/*/build/test-results/test/"
done
```

| Kết quả lần chạy cuối theo XML | 454dac80 | f5c2b5b5 |
|---|---|---|
| R1 · số task qua hai tick, sau đó loại lịch kẹt | 0, 0 rồi 1 | 0, 0 rồi 1 |
| R2 · HTTP relay cũ / mới, frame đầu | 204 / 204, END cũ | 204 / 204, END cũ |
| R3 · chờ theo DB từ lúc stub gửi 429, yêu cầu ≥ 120.000 ms | 119.367 ms | 119.350 ms |
| Ba ca đối chứng có sẵn | 3 đạt | 3 đạt |
| Ba ca mới | 3 thất bại, 0 lỗi hạ tầng, 0 bỏ qua | 3 thất bại, 0 lỗi hạ tầng, 0 bỏ qua |
| verifyModuleBoundaries | đạt | đạt |

Đã loại lượt thử dùng trùng repository fixture khiến test đối chứng GitCI trả 409. Patch cuối dùng repository và run ID riêng, dọn log job của test. Hai lần cuối đều dùng cùng patch. Các số liệu này tách khỏi p1-junit.csv của vòng trước. Sau sửa, chạy lại 6 ca trên commit ứng viên và các suite đầy đủ của ba module, kiểm tra không còn lỗi cũ lẫn lỗi mới.

## Bổ sung #174–#179 · 28-12-2026

**Phạm vi bàn giao.** Trong khoảng #151–#173, P0 gồm 11 PR và P1 gồm 12 PR. Không còn PR chưa phân nhóm trong khoảng đó. Sáu PR bổ sung đều đã merge vào develop. Theo thứ tự merge, #174 và #175 nằm trước #173 nên bản P1 đã chứa code của hai PR này. Ở đây review riêng cả sáu, không gán nhãn P2 hay mặc định mức rủi ro thấp. Tổng cộng 29 PR liên tiếp từ #151 tới #179.

Đã lấy diff từng squash commit so với cha, đối chiếu đủ 168 lượt file với Git gốc. Mốc test tích hợp là [f5c2b5b5](https://github.com/N-Tien-L/DevFlow/commit/f5c2b5b5). Các test bổ sung dùng bản sao riêng. Các liên kết CI dưới đây là workflow trên commit đã merge. Một workflow xanh có thể có job được bỏ qua theo phạm vi.

| PR | Review theo luồng | Đánh giá |
|---|---|---|
| [#174 · 5f117902](https://github.com/N-Tien-L/DevFlow/commit/5f117902) · [CI](https://github.com/N-Tien-L/DevFlow/actions/runs/52206023821) | Dockerfile.split bật VITE_SPLIT_STACK khi build. So features.ts với route matrix, App router, menu desktop/mobile, modal, lời nhắc giới hạn workspace và màn hình có reauth. | Bản split đã ẩn năm thao tác xóa và audit log liên quan A-01. Còn vấn đề cấu hình test F2. UI ẩn không thay thế kiểm tra tại gateway. |
| [#175 · 8a50338a](https://github.com/N-Tien-L/DevFlow/commit/8a50338a) · [CI](https://github.com/N-Tien-L/DevFlow/actions/runs/52209741376) | So mapping Gradle/Python, điều kiện needs, bước tổng hợp XML kể cả khi Gradle lỗi và CI Gate. Services A gồm Auth, Board. B gồm AI, GitCI, Notification. Gateway ở modules. | Hai shard có chạy trên CI #179. Bộ đếm vẫn có thể bỏ sót suite nếu chỉ còn XML dùng chung, xem F3. |
| [#176 · 8461bb56](https://github.com/N-Tien-L/DevFlow/commit/8461bb56) · [CI](https://github.com/N-Tien-L/DevFlow/actions/runs/52213119251) | Đối chiếu SSE GET /sse, POST /mcp/message, buffering Nginx, duyệt account ở Auth, ràng buộc phiên theo user và token, thời hạn, heartbeat, giới hạn request, bốn tool và kiểm tra lại membership khi câu trả lời kéo dài. | McpSplitIntegrationTest đạt 26/26, gồm ngắt phiên, Auth gián đoạn, mất membership trong lúc gọi, dữ liệu quá lớn, giới hạn provider và tra cứu lần chạy CI. Chưa thấy lỗi mới trong phạm vi này. Fixture local không chứng minh tương thích mọi MCP client ngoài hệ thống. |
| [#177 · 6d03b706](https://github.com/N-Tien-L/DevFlow/commit/6d03b706) · [CI](https://github.com/N-Tien-L/DevFlow/actions/runs/52214888290) | Board lọc task mở. AI lưu flag và outbox cùng transaction, khử trùng theo task, hạn, người nhận và mức cảnh báo. Notification đọc lại trạng thái, hạn và assignee trước khi phát, xử lý cả event bị giữ chờ. | AiDeadlineRiskIntegrationTest gốc đạt 30/30. Test thêm xác nhận giới hạn ưu tiên lịch gần nhất ở F4. Cần thống nhất kỳ vọng sản phẩm trước khi thay thuật toán. |
| [#178 · 0b7eb404](https://github.com/N-Tien-L/DevFlow/commit/0b7eb404) · [CI](https://github.com/N-Tien-L/DevFlow/actions/runs/52217016901) | Board khóa board trước khi đổi cột, đánh lại position, tăng version và ghi transition. GitCI nhận PR thiếu actor khi Auth gián đoạn. Đối chiếu mapping mã token, DATABASE_BUSY, Retry-After và nhãn TASK_ASSIGNED ở web. | Xác nhận sửa P1-01 ở cột chưa đầy. F1 ghi nhận cột đầy vẫn nhận task. A-03 còn mở, tài liệu #178 cũng mô tả nguy cơ bulk vượt 2 giây. |
| [#179 · f5c2b5b5](https://github.com/N-Tien-L/DevFlow/commit/f5c2b5b5) · [CI](https://github.com/N-Tien-L/DevFlow/actions/runs/52222794679) | Kiểm tra nhãn route hữu hạn, thời gian xử lý async, endpoint quản trị, pool, snapshot hàng đợi, dashboard và Prometheus. So cách lấy số UNCERTAIN với cách liệt kê job cho operator. | 12 job CI thành công gồm hai shard và CI Gate. Đã chạy riêng Prometheus và Grafana bằng image của overlay. F5 là chi phí truy vấn có thể giảm. |

### F1 · Trung bình · Git vượt trần số task của cột, giới hạn đã biết

[TaskMoveExecutor dòng 43](https://github.com/N-Tien-L/DevFlow/blob/f5c2b5b5/backend/board-impl/src/main/java/io/devflow/board/internal/TaskMoveExecutor.java#L43) mặc định 1.000 task, [dòng 240–244](https://github.com/N-Tien-L/DevFlow/blob/f5c2b5b5/backend/board-impl/src/main/java/io/devflow/board/internal/TaskMoveExecutor.java#L240-L244) từ chối cột đầy. [BoardGitEventConsumer dòng 287–316](https://github.com/N-Tien-L/DevFlow/blob/f5c2b5b5/backend/service-board/src/main/java/io/devflow/split/board/BoardGitEventConsumer.java#L287-L316) tính vị trí cuối và ghi move mà không kiểm tra trần. Đây là chênh lệch đã ghi tại [SPLIT_STACK_LIMITATIONS dòng 51](https://github.com/N-Tien-L/DevFlow/blob/f5c2b5b5/docs/SPLIT_STACK_LIMITATIONS.md#L51), không kết luận #178 tạo ra lỗi.

**Test đỏ.** gitMoveRespectsDefaultColumnCapacity tạo 1.000 thẻ active ở IN_PROGRESS bằng PostgreSQL rồi phát git.commit_linked cho task TODO. Consumer commit và ACK. Kỳ vọng cột giữ 1.000 thẻ, thực tế 1.001. Tám ca gốc của BoardGitEventHintsTest đều đạt. Assertion đếm dừng test trước hai assertion về hint và nguồn.

**Cách đóng.** Nếu cần parity, kiểm tra sức chứa dưới cùng khóa board trước UPDATE, dùng cấu hình chung, xử lý sự kiện không thể chuyển như monolith để không retry vô hạn. Kiểm tra 999/1.000, task archive, hai sự kiện tranh slot cuối, replay cùng event, không ghi nhầm transition hoặc phát CARD_MOVED khi bị từ chối. Nếu giữ ngoại lệ, cần quyết định sản phẩm minh thị.

### F2 · Test frontend phụ thuộc biến môi trường của tiến trình

[features.ts dòng 27–31](https://github.com/N-Tien-L/DevFlow/blob/f5c2b5b5/frontend/src/config/features.ts#L27-L31) đọc biến build. Cùng SHA, npm test mặc định đạt 918/918. Chạy `VITE_SPLIT_STACK=true npm test -- --maxWorkers=2` đạt 879, thất bại 39 trên 8 file. Phân bố gồm AccountPage 13, WorkspaceShell 6, WorkspaceSettingsPage 5, TaskDetailModal 5, BoardPage.crud 3, BoardSettingsModal 3, ColumnModal 3, BoardColumnView 1. Nhiều assertion tìm nút xóa, liên kết audit hoặc nhãn cũ. [AccountPage.test.tsx](https://github.com/N-Tien-L/DevFlow/blob/f5c2b5b5/frontend/src/pages/AccountPage.test.tsx#L256) đã tự đặt cờ cho test hai chế độ, các test khác vẫn có thể kế thừa môi trường bên ngoài.

14 test có tên khớp bộ lọc `split stack|split build|split gateway|in split` trong 10 file liên quan đều đạt, 168 ca không khớp bị lọc. Không tính 39 thất bại là 39 lỗi người dùng. Đề xuất đặt rõ chế độ trong setup của các test phụ thuộc chức năng, giữ riêng các test hai chế độ. Không thay đổi UI để làm xanh các test đòi hành động bị đóng.

### F3 · Khoảng trống trong kiểm tra độ đầy đủ của CI

[backend_shards.py dòng 130–138](https://github.com/N-Tien-L/DevFlow/blob/f5c2b5b5/scripts/ci/backend_shards.py#L130-L138) yêu cầu XML hợp lệ ở mỗi service. Khác với verify_app, không đối chiếu danh sách class dự kiến. Từ #179 mỗi deployable có thêm [test metrics chung](https://github.com/N-Tien-L/DevFlow/blob/f5c2b5b5/backend/build.gradle.kts#L92-L104). Chỉ cần suite chung còn chạy là báo cáo của một service có thể không rỗng dù test nghiệp vụ không được khám phá. Đây là thiếu sót trong kiểm tra inventory, không có bằng chứng CI hiện tại thực sự bỏ test hay bỏ qua Gradle thất bại.

**Đã thử trên bản sao.** Reports thật của services-a có 15 suite Auth và 24 suite Board, tổng 317 test. Chỉ sao chép TEST-io.devflow.split.ManagementMetricsTest.xml từ mỗi service vào cấu trúc build/test-results/test tương ứng của thư mục tạm. Chạy `python3 scripts/ci/backend_shards.py "$partial" services-a` vẫn exit 0 với 1 suite và 3 test mỗi service. Bước workflow còn yêu cầu Gradle thành công. Mất 311 test do lỗi discovery trong khi Gradle vẫn xanh sẽ không bị bước tổng hợp phát hiện. Đề xuất đối chiếu class đã discovery với XML theo module và thêm negative test cho trường hợp chỉ còn test chung.

### F4 · Giới hạn theo thiết kế của cảnh báo deadline

[DeadlineRiskScanJob dòng 181–201](https://github.com/N-Tien-L/DevFlow/blob/f5c2b5b5/backend/ai-impl/src/main/java/io/devflow/ai/internal/risk/DeadlineRiskScanJob.java#L181-L201) lấy cap + 1 rồi cắt còn cap. [Board sắp theo hạn và ID](https://github.com/N-Tien-L/DevFlow/blob/f5c2b5b5/backend/service-board/src/main/java/io/devflow/split/AiTaskReads.java#L55). Test repeatedCappedScansKeepSelectingTheSameHighRiskTasks hạ trần xuống 2, trả 3 task TODO cùng workspace hạn 1, 2, 3 giờ. Lượt một PARTIAL tạo 2 event. Lượt hai vẫn PARTIAL, tổng vẫn 2. Chỉ trả task thứ ba thì SUCCESS và tổng thành 3. Test dùng Board và Auth giả lập, outbox PostgreSQL thật.

Điều này phù hợp [spec dòng 132–143](https://github.com/N-Tien-L/DevFlow/blob/f5c2b5b5/openspec/specs/deadline-risk-detection/spec.md#L132-L143) về bắt đầu lại từ task khẩn nhất. Khác R1, chưa xem đây là bug bắt buộc sửa. Nên theo dõi số lượt PARTIAL liên tiếp và quyết định có cần bảo đảm phủ các task phía sau khi tồn đọng vượt trần mặc định 500 hay không.

### F5 · Thấp · Gauge AI tải toàn bộ danh sách để đếm

[AiSummaryWorker dòng 78–94](https://github.com/N-Tien-L/DevFlow/blob/f5c2b5b5/backend/service-ai/src/main/java/io/devflow/split/AiSummaryWorker.java#L78-L94) làm mới số job UNCERTAIN mỗi 5 giây kể cả khi provider tắt. [AiCiSummaryJobs dòng 131–132](https://github.com/N-Tien-L/DevFlow/blob/f5c2b5b5/backend/service-ai/src/main/java/io/devflow/split/ai/AiCiSummaryJobs.java#L131-L132) gọi size sau khi [store dòng 124–127](https://github.com/N-Tien-L/DevFlow/blob/f5c2b5b5/backend/service-ai/src/main/java/io/devflow/split/ai/AiCiSummaryJobStore.java#L124-L127) SELECT * và ORDER BY. #179 đã tách DB khỏi luồng scrape, song vẫn duy trì chi phí tải và dựng object định kỳ.

**Đo cục bộ.** compareUncertainGaugeWithSqlCount dùng 10.000 dòng tổng hợp trên PostgreSQL 17 và kiểm tra hai cách đều trả đúng 10.000. Loại cặp làm nóng, trung vị 5 cặp là 38,210 ms cho jobs.uncertain() và 10,546 ms cho COUNT(*). Đây là phép đo định hướng khi máy còn chạy test khác, không suy rộng thành SLA. Đề xuất thêm câu đếm trực tiếp cho gauge, giữ truy vấn danh sách riêng cho operator và giữ NaN khi DB lỗi.

### Bằng chứng kiểm thử bổ sung tại f5c2b5b5

- GitHub lúc 12 giờ 34 ngày 28-12-2026 giờ Việt Nam trả PR mới nhất #179 và danh sách mở rỗng. Không có PR #180 trong kết quả. Số liệu dưới đây là lượt mới, không cộng với P0 hay P1 vì suite trùng nhau.
- [Bảng XML tổng hợp](followup-junit.csv) có **3.307/3.307** test đạt trong 291 suite, không có skip, failure hoặc error. 10 module chạy cả suite và app chỉ chạy BoardPresenceStompIntegrationTest. verifyModuleBoundaries đạt. Services A có 317 test, B có 430. Cả hai bộ XML thật qua backend_shards.py.
- Python chạy unittest discover riêng ở scripts/ci đạt 14/14 và scripts/split đạt 118/118. OpenSpec validate --all --strict đạt 46/46. Frontend npm ci, lint, Vitest mặc định và build với VITE_SPLIT_STACK=true đạt. Vite cảnh báo kích thước chunk. Lượt Vitest bật cờ riêng có kết quả F2.
- Đã chạy overlay monitoring cô lập với Prometheus và Grafana, cấu hình 6 target, promtool check config đạt, datasource health OK, dashboard devflow-split có 12 panel. Cả 20 biểu thức nhận phản hồi success từ API query sau thay biến job và cửa sổ 1 phút. Đã dọn project và volume. Các target không kết nối tới sáu service thật trong lần chạy overlay riêng này. Kiểm tra scrape từng deployable bằng ManagementMetricsTest và PoolMetricsTest của từng service DB. Không suy ra tất cả biểu đồ đã có số liệu production.
- [Patch cho F1, F4, F5](followup-tests.patch) chỉ thay test. F1 đỏ, F4 và F5 xanh vì hai test sau đo hành vi hiện tại. Lượt thử F4 đầu dùng workspace mà Auth fixture không nhận diện. Đã loại kết quả đó, sửa fixture về cùng workspace và chạy lại thành công. Chưa tái chạy OAuth bên ngoài, push trên điện thoại, SMTP thật hay AI trả phí ở vòng bổ sung.

**Lệnh tái chạy.** Từ root đang chứa report, dùng JDK 21 và Docker. Lệnh thứ nhất kiểm tra source gốc. Lệnh thứ hai cố ý có một assertion đỏ ở F1 trước sửa. Tách thư mục lab khỏi nhánh dùng để sửa.

```bash
evidence="$PWD/docs/reviews/2026-12-28-t085"
lab=$(mktemp -d)
git archive f5c2b5b5 | tar -x -C "$lab" || exit 1
cd "$lab" || exit 1
(cd backend && ./gradlew --max-workers=3 --continue --rerun-tasks :verifyModuleBoundaries \
  :service-ai:test :service-notification:test :service-auth:test :service-board:test :service-gitci:test \
  :gateway:test :ai-impl:test :gitci-impl:test :auth-impl:test :notification-impl:test \
  :app:test --tests '*BoardPresenceStompIntegrationTest') || exit 1
git apply --check "$evidence/followup-tests.patch" && git apply "$evidence/followup-tests.patch" || exit 1
(cd backend && ./gradlew --max-workers=2 --continue :service-board:test --tests '*BoardGitEventHintsTest' \
  :service-ai:test --tests '*AiDeadlineRiskIntegrationTest.repeatedCappedScansKeepSelectingTheSameHighRiskTasks' \
  --tests '*AiCiSummaryProviderIntegrationTest.compareUncertainGaugeWithSqlCount')
```

### Thứ tự đề xuất cho Claude

1. Đọc H1, H2, M1, M2, A-03 và R1 trước. Xác nhận lại trên commit định sửa vì phần P0 dùng SHA cũ. Ba lỗi R1–R3 đã có kết quả đỏ trên f5c2b5b5.
2. Xử lý R2, R3 và quyết định parity cho F1. Đối chiếu H3, L1, P1-03 và F4 với yêu cầu sản phẩm. Không đổi hành vi chỉ để qua một test mô tả giới hạn.
3. Củng cố test F2, inventory F3 và chi phí F5. Sau sửa, chạy lại từng patch theo hướng dẫn, giữ test đối chứng, kiểm tra hồi quy của module và ghi commit đã xác nhận. Các mục B còn thiếu bằng chứng thiết bị hoặc provider phải được xác minh riêng.
