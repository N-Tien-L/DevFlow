# Đưa hệ năm dịch vụ lên mạng

[English](DEPLOY_SPLIT.md)

Chọn một trong hai cách và làm lần lượt từ trên xuống.

| Cách | Dùng khi | Cần có |
|---|---|---|
| **A. Máy chủ** (mục 1 đến 9) | Cần một địa chỉ thật, chạy lâu dài | VPS 4 vCPU, RAM 8 GiB, ổ đĩa 100 GB, x86-64, Linux |
| **B. Tunnel** (mục 1, 2 và 10) | Thử với điện thoại trong vài giờ | Máy tính của bạn và Cloudflare |

`scripts/split/hosted.sh` làm mọi việc. Script từ chối khởi động nếu còn giá trị dùng cho demo, thiếu giá trị, hoặc chứng chỉ
không được điện thoại tin cậy, và nói rõ mục nào sai. Chạy không kèm lệnh để xem danh sách lệnh.
Mọi thứ riêng tư nằm trong `~/.local/state/devflow-hosted` (dưới đây gọi là *state*), không bao giờ nằm trong repo.

## 1. Chuẩn bị

- [ ] **Tên miền** có DNS ở Cloudflare. Hai tên: `app.` cho ứng dụng và API, `files.` cho tệp đính kèm.
- [ ] **Turnstile**: Cloudflare, Turnstile, *Add widget*, host name `app.<tên miền>`. Giữ lại site key và secret key.
- [ ] Tài khoản **SMTP**, ví dụ Brevo. Xác minh địa chỉ gửi, đặt SPF và DKIM cho tên miền. Một số nhà cung cấp chỉ nhận
      IP đã khai báo: hãy cho phép địa chỉ của máy chủ.
- [ ] **GitHub OAuth app** (tùy chọn): callback `https://app.<tên miền>/api/v1/auth/oauth/github/callback`.
- [ ] **Khóa AI** (tùy chọn): Gemini hoặc OpenAI, có đặt giới hạn chi tiêu.
- [ ] **GitHub App** (tùy chọn, để xem reviewer và check): [README](../scripts/split/README.md#pull-request-details-from-github).
      Làm sau lần triển khai đầu, vì cần ID của repo đã kết nối. Thay cho lệnh `demo.sh` trong đó, hãy đặt `DEVFLOW_GITHUB_APP=true`
      (log CI: `DEVFLOW_GITHUB_LOGS=true`) trong `hosted.env` rồi chạy `scripts/split/hosted.sh up`.
- [ ] **Máy dùng để build và máy chạy hệ thống**: x86-64, Docker Engine 28 trở lên, Compose 2.30 trở lên, git, Python 3, OpenSSL 3,
      curl và jq. Image build trên máy ARM không chạy được trên máy chủ x86-64. Cách B cần thêm `cloudflared`.

Riêng cách A:

- [ ] **Máy chủ** có một user thuộc nhóm `docker`. SSH chỉ cho phép bằng khóa. Tường lửa của nhà cung cấp chỉ mở cổng 22 và 443.
      Cổng do Docker mở không đi qua `ufw`.
- [ ] **DNS**: bản ghi A cho `app` và `files` trỏ về máy chủ, chế độ *DNS only* (đám mây xám). Không tạo bản ghi AAAA.

## 2. Cấu hình

Trên máy sẽ chạy hệ thống:

```sh
git clone https://github.com/N-Tien-L/DevFlow.git && cd DevFlow
git checkout --detach <commit>            # một bản phát hành là đúng một commit, không có thay đổi cục bộ
scripts/split/hosted.sh init
nano ~/.local/state/devflow-hosted/hosted.env
```

- [ ] Điền `hosted.env`. Mỗi mục ghi rõ dùng để làm gì, lấy ở đâu và thiếu thì hỏng gì
      ([mẫu](../deploy/split/hosted.env.example)).
- [ ] Điền các tệp trống trong *state*`/secrets`: `auth_turnstile`, `smtp_password` và, nếu dùng, `auth_github_client` và
      `ai_provider_key`. Các tệp này chỉ đọc: chạy `chmod u+w` trước, `chmod 0444` sau.
- [ ] **Sao chép *state* sang một nơi an toàn khác**, và làm lại sau mỗi lần thay đổi. Bản sao lưu không chứa nó, và thiếu nó thì không
      đọc được bản sao lưu nào. Tệp này chứa mọi mật khẩu, nên hãy giữ kín:

```sh
(umask 077; tar -C ~/.local/state --exclude=devflow-hosted/backups --exclude=devflow-hosted/tmp -czf ~/devflow-state.tar.gz devflow-hosted)
```

## 3. Chứng chỉ (chỉ máy chủ)

Cổng 80 luôn đóng, nên phải chứng minh tên miền qua DNS. Ví dụ với [acme.sh](https://github.com/acmesh-official/acme.sh), chạy bằng
chính user đó và một token Cloudflare chỉ được sửa DNS của tên miền này:

```sh
export CF_Token=... CF_Zone_ID=...
acme.sh --issue --server letsencrypt --dns dns_cf -d app.<tên miền> -d files.<tên miền>
mkdir -p -m 700 ~/cert
acme.sh --install-cert --ecc -d app.<tên miền> --fullchain-file ~/cert/chain.pem --key-file ~/cert/key.pem \
  --reloadcmd "cd ~/DevFlow && scripts/split/hosted.sh certificate ~/cert/chain.pem ~/cert/key.pem"
```

- [ ] Lệnh cuối trả về `Certificate installed`. acme.sh tự chạy lại lệnh này sau mỗi lần gia hạn.

## 4. Triển khai lần đầu

Build trên máy tính của bạn để máy chủ không tốn bộ nhớ. Máy tính cần đúng commit đó, không cần mật khẩu hay khóa nào. Site key
là giá trị công khai. Cũng có thể chạy `build` trên máy chủ khi chưa có gì khác chạy ở đó.

```sh
scripts/split/hosted.sh build <site key>               # máy tính của bạn
scripts/split/hosted.sh save ~/devflow-images.tar.gz   # in ra mã kiểm tra
scp ~/devflow-images.tar.gz <máy chủ>:
scripts/split/hosted.sh load ~/devflow-images.tar.gz <mã kiểm tra>   # máy chủ, trong ~/DevFlow
scripts/split/hosted.sh check
scripts/split/hosted.sh up
```

- [ ] `up` kết thúc bằng `Release ... runs at https://app.<tên miền>`.
- [ ] `scripts/split/hosted.sh status` cho thấy mọi container đều healthy, và chỉ `0.0.0.0:443` là công khai.
- [ ] Từ một mạng khác, `nc -zv <máy chủ>` tới các cổng 5432, 8080, 9000, 9090 và 3001 đều thất bại.
- [ ] Chạy `scripts/split/hosted.sh backup first` và chép *state*`/backups/first` sang máy khác.

## 5. Tài khoản đầu tiên

- [ ] Mở `https://app.<tên miền>/register`, đăng ký, mở liên kết trong email và tạo workspace. Không có tài khoản quản trị: ai tạo
      workspace thì sở hữu workspace đó. Bất kỳ ai cũng đăng ký được.
- [ ] Đính kèm một tệp vào thẻ rồi mở lại.
- [ ] Kết nối một repo trong cài đặt workspace, chép địa chỉ webhook và secret sang GitHub, đợi ping màu xanh.
- [ ] Mở ứng dụng trên điện thoại bằng dữ liệu di động, rồi chạy `scripts/split/hosted.sh watch 1`. Không được có cảnh báo
      `every address is private`.
- [ ] Kiểm tra chỉ đọc. Lấy `accessToken` trong trình duyệt (công cụ nhà phát triển, *Session storage*, `devflow.session.v1`). Token
      sống 15 phút. Phép kiểm tra chỉ đọc, và báo lỗi nếu có câu trả lời nào đặt cookie:

```sh
(umask 077; cat > /tmp/token)     # dán, Enter, Ctrl-D
SMOKE_ACCESS_TOKEN_FILE=/tmp/token scripts/split/hosted.sh probe; rm /tmp/token
```

## 6. Ứng dụng di động

| Cài đặt | Giá trị |
|---|---|
| `EXPO_PUBLIC_API_URL` | `https://app.<tên miền>`, không có dấu gạch chéo ở cuối. Realtime dùng `wss://` và `/ws` trên cùng host |
| Đăng nhập GitHub | Dùng chung OAuth app. Ứng dụng quay lại qua `devflow://oauth/github/callback`, nên cần bản build development hoặc release: Expo Go không mở được |
| Kiểm tra bot | Chỉ đặt `DEVFLOW_MOBILE_TURNSTILE_HOSTNAME` nếu ứng dụng hiện phép kiểm tra trên trang của host khác. Khi đó thêm host ấy vào widget |
| Thông báo đẩy | `NOTIFICATION_PUSH_ENABLED=true`, và bản build có thông tin xác thực push |

- [ ] Trên điện thoại: đăng nhập, mở bảng, di chuyển một thẻ trên web và thấy thẻ di chuyển, mở hộp thư.

Sau khi sửa `hosted.env` hoặc một tệp trong *state*`/secrets`, ví dụ mật khẩu SMTP mới hay repo khác cho GitHub App, chạy lại
`scripts/split/hosted.sh up`. Lệnh này khởi động lại những dịch vụ dùng giá trị đó và ghi rõ dịch vụ nào. Đổi site key của Turnstile thì phải `build` lại.

## 7. Nâng cấp và quay lại

```sh
scripts/split/hosted.sh status                     # ghi lại commit đang chạy: đây là <commit cũ>
git fetch origin
scripts/split/hosted.sh load <tệp> <mã kiểm tra>   # image của commit mới, như mục 4
scripts/split/hosted.sh upgrade <commit mới>
scripts/split/hosted.sh probe                      # với token mới, như mục 5
scripts/split/hosted.sh watch 30
```

`upgrade` kiểm tra cấu hình của bạn với commit mới trước. Sau đó script đóng ứng dụng, ghi bản sao lưu `<cũ>-before-<mới>-<thời gian>`,
chuyển sang commit mới, chạy migration và khởi động lần lượt từng dịch vụ. Nếu việc sao lưu hoặc chép sang máy khác thất bại, script tự
khởi động lại bản cũ.

**Dừng và quay lại** khi `upgrade` hoặc `watch` thất bại, không đăng nhập được, có người thấy dữ liệu của workspace khác, mất sự kiện,
hoặc realtime không hoạt động:

```sh
scripts/split/hosted.sh close                      # chỉ khi phải chặn người dùng ngay. Các dịch vụ vẫn chạy
scripts/split/hosted.sh rollback <commit cũ>
```

`rollback` giữ nguyên dữ liệu. Script đóng ứng dụng, đợi đến khi không còn sự kiện nào mà bản cũ không hiểu, rồi khởi động bản cũ. Lệnh này
cũng chạy được sau `down`.

Workspace và tài khoản được xóa dần ở chế độ nền. Khi nâng cấp, các lượt xóa đang dở tự chạy tiếp. Phiên bản có trước chức năng này giữ lại
các lượt xóa đó nhưng **không** chạy chúng, nên dữ liệu vẫn còn cho đến khi bạn nâng cấp lại. `rollback` sẽ cảnh báo. Để kiểm tra trước:

```sh
docker exec $(docker ps -q --filter name=devflow-hosted-postgres-1) psql -U postgres -d devflow_auth -Atc "SELECT count(*) FROM split_erasure_jobs"   # nên là 0
```

### Khi một lệnh dừng giữa chừng

Mọi lệnh thất bại giữa chừng đều kết thúc bằng một dòng: `STOPPED: <việc gì>. The app is open|closed. Next: <lệnh>` (*open*: ứng dụng đang mở,
*closed*: đang đóng). Hãy chạy đúng lệnh sau `Next:`. Sau đó, kể cả khi mất điện hoặc lệnh bị kill,
`scripts/split/hosted.sh status` cho biết lệnh tiếp theo: hãy chạy lệnh đó, và lặp lại đến khi `status` không còn hiện `Next`. Nếu dòng đó nêu một
`COMPOSE_PROJECT_NAME` khác, hãy sửa mục này trong `hosted.env` trước. Mỗi lúc chỉ một lệnh được chạy, nên bản sao lưu ban đêm sẽ từ chối chạy khi
đang nâng cấp, và ngược lại.

- **`rollback` bị từ chối.** Bản mới vẫn được triển khai phía sau ứng dụng đã đóng, dữ liệu chưa bị thay đổi. `up` mở lại bản mới.
  - *does not answer* (không trả lời): xem `docker ps`, rồi chạy lại lệnh.
  - Sự kiện *unsent* hoặc *queued* (chưa gửi, đang chờ): một dịch vụ của bản mới không hoạt động. Chạy lại một lần. Nếu vẫn bị từ chối, khôi
    phục bản sao lưu trước khi nâng cấp (mục 8). Những gì ghi sau thời điểm đó sẽ mất.
  - Sự kiện *quarantined* (bị cách ly): liệt kê, gửi lại từng sự kiện theo đúng thứ tự này, rồi chạy lại `rollback`.

```sh
P=$(docker ps -q --filter name=devflow-hosted-postgres-1)       # nếu đặt COMPOSE_PROJECT_NAME khác thì dùng tên đó
for db in board gitci ai notification; do echo $db; docker exec $P psql -U postgres -d devflow_$db -Atc \
  "SELECT event_id, reason FROM split_transport_quarantine WHERE replayed_at IS NULL ORDER BY aggregate_id, sequence_number"; done
scripts/split/hosted.sh replay <gitci|ai|notification> --event-id <id> --operator <tên bạn, không dấu> --reason <lý do, không dấu> \
  --token-file ~/.local/state/devflow-hosted/secrets/replay_token
```

Sự kiện bị `board` cách ly thì không gửi lại được. Khi đó chỉ còn cách khôi phục.

- **Bản cũ không khởi động được** sau `rollback`. Chạy lại lệnh một lần, rồi khôi phục bản sao lưu trước khi nâng cấp.

## 8. Sao lưu và khôi phục

`scripts/split/hosted.sh backup` đóng ứng dụng khoảng một phút, rồi ghi các cơ sở dữ liệu và tệp đính kèm, đã mã hóa, vào *state*`/backups`.
Trong lúc chạy, lệnh cần dung lượng đĩa trống khoảng gấp ba lần dữ liệu. Nếu thiếu, lệnh từ chối trước khi dừng bất cứ thứ gì. Bản chưa mã hóa
chỉ nằm trong *state*`/tmp` khi lệnh đang chạy. Nếu lệnh bị kill, lần `up`, `backup` hoặc `restore` kế tiếp sẽ xóa chúng.

- [ ] Chạy mỗi đêm, ví dụ bằng cron, và đặt `SPLIT_BACKUP_OFFHOST_HOOK` là đường dẫn đầy đủ của script chép bản sao lưu sang máy khác. Tự xóa
      các bản cũ.

Một bản sao lưu chỉ khôi phục được với đúng commit đã ghi nó. Tệp *state*`/backups/<tên>/commit` ghi commit đó. Bản sao lưu trước nâng cấp thuộc
commit **cũ**.

**Khôi phục sẽ đưa trở lại mọi workspace và tài khoản đã bị xóa sau thời điểm sao lưu**, và những người đó lại đăng nhập được. Danh sách các lượt
xóa này chỉ có trong volume cũ. Mất volume cũ thì không lập lại được danh sách. Vì vậy, trước bước 5, trên máy chủ cũ, khi PostgreSQL của nó đang
chạy (nếu không chạy: `docker start devflow-hosted-postgres-1`), hãy ghi lại kết quả của các lệnh sau:

```sh
P=$(docker ps -q --filter name=devflow-hosted-postgres-1)       # nếu đặt COMPOSE_PROJECT_NAME khác thì dùng tên đó
docker exec $P psql -U postgres -d devflow_auth -Atc "SELECT 'account', user_id, deleted_at FROM account_deletion_audit WHERE deleted_at > '<thời điểm sao lưu>'
  UNION ALL SELECT kind || ' (chưa xong)', subject_id, created_at FROM split_erasure_jobs"
docker exec $P psql -U postgres -d devflow_board -Atc "SELECT 'workspace', workspace_id, erased_at FROM split_erased_workspaces WHERE erased_at > '<thời điểm sao lưu>'"
```

Để khôi phục:

1. Chỉ khi dùng **máy chủ mới**: làm mục 1 **trừ các bản ghi DNS** và clone repo, nhưng **không** chạy `init`. Giải nén bản sao *state* bằng
   `mkdir -p ~/.local/state/devflow-hosted/backups && tar -C ~/.local/state -xzf devflow-state.tar.gz`, và đặt bản sao lưu vào *state*`/backups/<tên>`.
2. Chuyển sang đúng commit: `git checkout --detach $(cat ~/.local/state/devflow-hosted/backups/<tên>/commit)`.
3. Nạp image của commit này bằng `load`, hoặc build lại (mục 4). Trên máy chủ cũ thì image vẫn còn.
4. Chỉ khi dùng **máy chủ mới**: làm mục 3 trên máy này, kể cả khi chứng chỉ đã chép còn hạn. Nếu không thì không có gì tự gia hạn nó. Làm được
   trước khi DNS trỏ về máy này.
5. Chỉ khi dùng **máy chủ cũ**: `scripts/split/hosted.sh down`. Sau đó đặt `COMPOSE_PROJECT_NAME` khác trong `hosted.env`, ví dụ
   `devflow-hosted-2`. Các volume hỏng được giữ nguyên.
6. `scripts/split/hosted.sh restore <tên>`.
7. Đăng nhập và mở một thẻ có tệp. Với máy chủ mới, đến lúc này mới tạo hoặc sửa các bản ghi DNS ở mục 1 để trỏ về nó.
8. Yêu cầu xóa lại các workspace và tài khoản trong danh sách. Chỉ chủ workspace và chủ tài khoản làm được, ngay trong ứng dụng và bằng mật khẩu
   của họ, nên hãy báo cho họ. Tên của họ nằm trong `devflow_auth` vừa khôi phục: `SELECT id, name, owner_id FROM workspaces` và
   `SELECT id, email FROM users`. Giữ volume cũ cho đến khi xong việc này.

Không dịch vụ nào chạy cho đến khi số dòng, tệp và quyền khớp với bản sao lưu. Các sự kiện đang chờ được gửi lại từ cơ sở dữ liệu. Nếu lệnh dừng:

- *is not empty* (không trống): lần thử hỏng đã để lại volume. Đặt `COMPOSE_PROJECT_NAME` theo thông báo và làm lại bước 6. Khi
  chưa khôi phục xong, `up` sẽ từ chối, vì nếu chạy thì sẽ mở một ứng dụng trống. Nếu muốn thôi khôi phục và dùng lại volume cũ, đặt lại
  `COMPOSE_PROJECT_NAME` cũ rồi chạy `up`. Khi đã khôi phục
  xong, xóa volume của lần hỏng theo tên: `docker volume ls`, rồi `docker volume rm <tên>`.
- *cannot be recovered: their source row was deleted*: dịch vụ nhận đã mất các sự kiện này. Chấp nhận điều đó bằng
  `scripts/split/hosted.sh restore --resume --accept-source-loss`.

## 9. Cần theo dõi

- `scripts/split/hosted.sh watch 30` dừng với lỗi khi một dịch vụ hỏng quá 2 phút, quá 1 % câu trả lời là 5xx trong 5 phút, hoặc p95 trên 1 giây
  suốt 10 phút.
- `scripts/split/hosted.sh status`: bộ nhớ gần giới hạn, đầy ổ đĩa, ngày hết hạn chứng chỉ.
- Biểu đồ: `ssh -L 3001:127.0.0.1:3001 <máy chủ>`, rồi `http://127.0.0.1:3001`, user `admin`, mật khẩu trong
  *state*`/secrets/grafana_admin_password`. Chú ý các sự kiện bị cách ly (quarantined). Không có cảnh báo tự động.
- Trang sử dụng của nhà cung cấp AI và SMTP.

## 10. Thử qua Cloudflare Tunnel

Hệ thống chỉ lắng nghe trên loopback, còn `cloudflared` chuyển lưu lượng. Dùng tunnel **có tên** trong tài khoản của bạn. Địa chỉ nhanh
`trycloudflare.com` đổi mỗi lần chạy và chỉ có một tên, nên đăng nhập, GitHub và tệp đính kèm sẽ hỏng.

**Phần công khai**: toàn bộ ứng dụng cho bất kỳ ai biết địa chỉ, kể cả đăng ký, và tệp qua liên kết có chữ ký. Grafana, Prometheus, cơ sở dữ liệu
và các cổng khác của bạn thì không. Cloudflare đọc được lưu lượng, vì TLS kết thúc ở đó.

- [ ] Làm mục 2 với `DEVFLOW_TUNNEL=true` và `DEVFLOW_EDGE_PORT=8443`. Không cần chứng chỉ, không tự tạo bản ghi DNS.
- [ ] `scripts/split/hosted.sh build <site key>` rồi `scripts/split/hosted.sh up`.
- [ ] Tạo tunnel:

```sh
cloudflared tunnel login
cloudflared tunnel create devflow
cloudflared tunnel route dns devflow app.<tên miền>
cloudflared tunnel route dns devflow files.<tên miền>
```

- [ ] Viết `~/.cloudflared/config.yml`:

```yaml
tunnel: devflow
credentials-file: /home/<bạn>/.cloudflared/<id tunnel>.json
ingress:
  - hostname: app.<tên miền>
    service: https://127.0.0.1:8443
    originRequest: {originServerName: app.<tên miền>, caPool: /home/<bạn>/.local/state/devflow-hosted/secrets/tls_fullchain}
  - hostname: files.<tên miền>
    service: https://127.0.0.1:8443
    originRequest: {originServerName: files.<tên miền>, caPool: /home/<bạn>/.local/state/devflow-hosted/secrets/tls_fullchain}
  - service: http_status:404
```

- [ ] `cloudflared tunnel run devflow`. Từ lúc này ứng dụng là công khai. Làm tiếp mục 5 và 6.

**Giới hạn**: trong Cloudflare, *Security*, *WAF*, chặn mọi request tới hai tên này không đến từ quốc gia của bạn hoặc từ địa chỉ điện thoại của bạn.
Webhook của GitHub khi đó cần ngoại lệ cho `/api/v1/gitci/webhook/github`. Đừng đặt Cloudflare Access phía trước: ứng dụng di động không qua được trang
đăng nhập của nó.

**Dừng**: Ctrl-C trong `cloudflared`, rồi `cloudflared tunnel delete devflow`, xóa hai bản ghi DNS, và chạy `scripts/split/hosted.sh down`.

## 11. Giới hạn

- `rollback` đã được diễn tập từ phiên bản có chức năng xóa thẻ và board, và từ phiên bản có nhật ký hoạt động gộp, về phiên bản ngay
  trước mỗi bản. Cơ sở dữ liệu giữ các migration
  mới hơn, và những gì đã xóa xong vẫn mất. Các lượt xóa đang dở thì chờ (mục 7), còn khôi phục sẽ đưa dữ liệu đã xóa trở lại (mục 8). Trước một lần nâng cấp sau này, hãy kiểm tra rằng migration của nó chỉ thêm mới. Nếu có migration
  xóa hoặc sửa thứ mà bản cũ đang dùng, chỉ khôi phục (mục 8) mới đưa được bản cũ trở lại.
- Ứng dụng đóng khi nâng cấp, sao lưu và khôi phục. Chỉ có một máy chủ, không có dự phòng.
- Sau đám mây cam của Cloudflare, mọi khách dùng chung giới hạn theo địa chỉ. Hãy dùng *DNS only* hoặc cách B.
- Xem thêm [các giới hạn còn lại của hệ split](SPLIT_STACK_LIMITATIONS.md).
