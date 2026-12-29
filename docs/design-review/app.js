// Local design study. All data lives in this tab.
const root = document.querySelector("#app"),
  dlg = document.querySelector("dialog");
const params = new URLSearchParams(location.search);
let variant = ["a", "b"].includes(params.get("v")) ? params.get("v") : "c",
  split = variant !== "a",
  dark = params.has("dark") ? params.get("dark") === "1" : !split;
let view = split ? "list" : "board",
  page = "project",
  selected = 6,
  filter = "",
  lane = 1;
const names = ["Tiến Lâm", "Xuân Lê", "Minh Anh", "Quang Huy"];
const statuses = ["Cần làm", "Đang làm", "Chờ duyệt", "Hoàn thành"];
const tasks = [
  [
    1,
    0,
    "Thiết kế API thanh toán VNPay",
    "Backend",
    0,
    3,
    19,
    "1/3",
    "Thống nhất dữ liệu gửi sang VNPay và cách xử lý kết quả thanh toán cho mỗi đơn hàng.",
  ],
  [
    2,
    0,
    "Sửa lỗi hiển thị số dư sau hoàn tiền",
    "Bug",
    2,
    3,
    17,
    "",
    "Cập nhật số dư sau khi giao dịch hoàn tiền thành công mà không cần tải lại trang.",
  ],
  [
    3,
    0,
    "Chuẩn hóa thông báo lỗi giao dịch",
    "Frontend",
    1,
    2,
    21,
    "",
    "Viết lại hướng dẫn cho các trường hợp hết hạn và ngân hàng từ chối giao dịch.",
  ],
  [
    4,
    1,
    "Tối ưu truy vấn board snapshot",
    "Backend",
    1,
    3,
    23,
    "3/5",
    "Giảm số lần đọc dữ liệu khi mở board lớn. Đo lại độ trễ sau khi thay đổi truy vấn.",
    142,
  ],
  [
    5,
    1,
    "Viết tài liệu cấu hình MCP client",
    "Docs",
    3,
    1,
    20,
    "2/4",
    "Bổ sung ví dụ kết nối từ trình soạn thảo và hướng dẫn kiểm tra trạng thái kết nối.",
  ],
  [
    6,
    2,
    "Hiển thị PR và CI trong chi tiết công việc",
    "Frontend",
    0,
    2,
    20,
    "4/4",
    "Hiển thị pull request liên quan cùng kết quả kiểm tra mới nhất để người duyệt có thể quyết định ngay trong DevFlow.",
    148,
  ],
  [
    7,
    2,
    "Sửa liên kết trong thông báo đồng bộ",
    "Bug",
    2,
    2,
    18,
    "",
    "Mở đúng thẻ khi truy cập từ thông báo, kể cả khi đang ở board khác.",
    147,
  ],
  [
    8,
    3,
    "Thêm chế độ xem lịch và dòng thời gian",
    "Frontend",
    2,
    3,
    14,
    "",
    "Cho phép theo dõi công việc theo ngày bắt đầu và hạn hoàn thành.",
    141,
  ],
  [
    9,
    3,
    "Xác thực lại trước khi xóa tài khoản",
    "Backend",
    0,
    3,
    13,
    "",
    "Xác nhận danh tính trước khi thực hiện thao tác xóa tài khoản.",
    140,
  ],
  [
    10,
    3,
    "Cập nhật quy trình chạy CI",
    "CI",
    3,
    1,
    12,
    "",
    "Tách các bước kiểm tra để xác định lỗi build nhanh hơn.",
    138,
  ],
].map(([id, s, title, tag, who, priority, day, checks, desc, pr]) => ({
  id,
  s,
  title,
  tag,
  who,
  priority,
  day,
  checks,
  desc,
  pr,
}));
const esc = (s) =>
  String(s)
    .replaceAll("&", "&amp;")
    .replaceAll("<", "&lt;")
    .replaceAll(">", "&gt;")
    .replaceAll('"', "&quot;");
const ic = (id, size = 16) =>
  `<svg aria-hidden="true" width="${size}" height="${size}" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">${icons[id]}</svg>`;
const code = (t) => "T-" + String(t.id).padStart(3, "0");
const btn = (action, icon, text = "", cls = "", label = "") =>
  `<button data-act="${action}" ${["a", "b", "c", "board", "list"].includes(action) || action.startsWith("lane:") ? 'aria-pressed="' + Boolean(cls) + '"' : ""} class="${cls}" ${label ? 'aria-label="' + label + '" title="' + label + '"' : ""}>${icon ? ic(icon) : ""}${text}</button>`;
function avatar(i) {
  const color = ["#a6cafa", "#f3c390", "#e1b0cc", "#97d6be"][i];
  const hair = [
    "M5 15Q2 2 16 3T26 16L21 10Q15 14 9 12L7 17",
    "M5 17L3 9L8 10L6 5L14 6L19 2Q31 7 25 17L21 11L9 12L7 17",
    "M3 24Q0 3 15 3T29 24L23 26L22 14L16 9Q14 13 8 14L9 26",
    "M5 17Q0 13 4 8Q3 4 10 4Q13 0 18 3Q26 1 26 8Q31 10 26 17L22 12Q16 15 8 12",
  ][i];
  return `<svg class="avatar" role="img" aria-label="${names[i]}" viewBox="0 0 32 32"><title>${names[i]}</title><rect width="32" height="32" fill="${color}"/><path d="M3 33Q16 16 29 33" fill="${["#32509b", "#943c26", "#7f3680", "#126952"][i]}"/><ellipse cx="16" cy="16" rx="10" ry="11" fill="${i === 3 ? "#d88e68" : "#ffdbba"}"/><path fill="#2b2532" d="${hair}"/><path d="M12 16v1m8-1v1m-6 4q2 2 4 0" stroke="#342333" stroke-width="1.55" fill="none" stroke-linecap="round"/>${i === 1 ? '<path fill="none" stroke="#352735" d="M8 15h6v4H8zM17 15h6v4h-6zm-3 1h3"/>' : ""}</svg>`;
}
const brand = `<div class="brand"><svg width="28" height="28" viewBox="0 0 32 32" fill="currentColor" aria-hidden="true"><path d="M1 5H17Q20 5 22 7L31 16L20 27H10L21 16L16 11H7Z"/><path d="M1 14H12L14 16L6 24L1 19L4 16Z"/></svg>DevFlow</div>`;
function progress() {
  const done = tasks.filter((t) => t.s === 3).length;
  let mountains =
    '<svg class="hills" viewBox="0 0 200 76" aria-hidden="true"><circle cx="148" cy="28" r="18" fill="currentColor" opacity=".84"/>';
  for (let i = 0; i < 3; i++) {
    const ys = [
      [44, 38, 31, 36, 23, 15, 25, 32, 41, 29, 22],
      [46, 50, 37, 42, 39, 28, 37, 49, 40, 48, 32],
      [57, 53, 59, 55, 48, 50, 52, 59, 55, 53, 45],
    ][i];
    let d = "M0 76";
    for (let x = 0; x < 100; x++) {
      const j = Math.floor(x / 10),
        r = x / 10 - j;
      d +=
        "V" +
        Math.round(
          (ys[j] * (1 - r) + ys[j + 1] * r + Math.sin(8 * x) * 1.8) / 2,
        ) *
          2 +
        "h2";
    }
    mountains +=
      '<path fill="currentColor" opacity="' +
      [0.24, 0.44, 0.84][i] +
      '" d="' +
      d +
      'V76Z"/>';
  }
  return `<button data-act="report" class="sprint">${mountains}</svg><strong>Sprint 12 ${ic("arrow-up-right", 14)}</strong><small>${done}/${tasks.length} hoàn thành</small><span class="meter"><i style="width:${(100 * done) / tasks.length}%"></i></span></button>`;
}
function nav() {
  const active = (p) => (p === page ? "on" : "");
  return `<aside>${brand}<nav>
 ${btn("search", "search", "Tìm kiếm <kbd>Ctrl K</kbd>", "find")}
 ${btn("inbox", "inbox", 'Hộp thư <span class="count">2</span>')}
 ${btn("mine", "square-check-big", "Việc của tôi", active("mine"))}
 <small class="section">Core Engineering</small>
 ${btn("project", "layers", "Thanh toán", active("project"))}
 ${btn("report", "chart-line", "Báo cáo", active("report"))}
 ${btn("team", "users", "Thành viên")}
 </nav><div class="foot">${progress()}<div class="profile">${avatar(0)}Tiến Lâm</div></div></aside>`;
}
function tools() {
  return `<div class="tools">${welcome ? "" : btn("login", "arrow-right-to-line", "", "icon", "Xem đăng nhập")}<div class="variants" aria-label="Phương án thiết kế">${btn("a", "", "A", !split ? "chosen" : "", "A · Kanban")}${btn("b", "", "B", variant === "b" ? "chosen" : "", "B · Danh sách và chi tiết")}${btn("c", "", "C", variant === "c" ? "chosen" : "", "C · Giao diện B với thanh bên A")}</div>${btn("theme", dark ? "sun" : "moon", "", "icon", dark ? "Chế độ sáng" : "Chế độ tối")}</div>`;
}
const status = (s) =>
  `<span class="status s${s}">${ic(["circle-dashed", "circle-play", "circle-dot", "circle-check"][s], 17)}${statuses[s]}</span>`;
const tag = (t) => `<span class="tag ${t.tag}">${t.tag}</span>`;
const priority = (t) =>
  `<span class="priority p${t.priority}" role="img" aria-label="Ưu tiên ${["", "thấp", "trung bình", "cao"][t.priority]}" title="Ưu tiên ${["", "thấp", "trung bình", "cao"][t.priority]}"><i></i><i></i><i></i></span>`;
function card(t) {
  return `<button data-act="open:${t.id}" class="card"><span class="row meta"><code>${code(t)}</code>${priority(t)}<span class="spacer"></span>${avatar(t.who)}</span>
 <strong>${esc(t.title)}</strong><span class="row details">${tag(t)}${t.checks ? ic("square-check", 14) + t.checks : ""}${t.pr ? ic([8, 9, 10].includes(t.id) ? "git-merge" : "git-pull-request", 14) + "#" + t.pr : ""}<span class="spacer"></span>${t.day ? ic("calendar-days", 14) + t.day + "/12" : ""}</span></button>`;
}
function board(set) {
  return `<div class="lanes">${statuses.map((s, i) => btn("lane:" + i, "", status(i) + '<span class="count">' + set.filter((t) => t.s === i).length + "</span>", i === lane ? "on" : "")).join("")}</div><div class="board">${statuses
    .map((s, i) => {
      const group = set.filter((t) => t.s === i);
      return `<section class="column ${i === lane ? "current" : ""}"><div class="colhead">${status(i)}<span class="count">${group.length}</span><span class="spacer"></span>${btn("new:" + i, "plus", "", "icon", "Thêm vào " + s)}</div>${group.map(card).join("")}${btn("new:" + i, "plus", "Thêm việc", "add")}</section>`;
    })
    .join("")}</div>`;
}
function list(set) {
  const active =
    set.find((t) => t.id === selected) ||
    statuses.flatMap((_, i) => set.filter((t) => t.s === i))[0];
  return `<div class="split"><div class="table">${statuses
    .map((s, i) => {
      const group = set.filter((t) => t.s === i);
      return group.length
        ? `<div class="colhead">${status(i)}<span class="count">${group.length}</span></div>` +
            group
              .map(
                (t) =>
                  `<button aria-pressed="${active === t}" class="entry ${active === t ? "selected" : ""}" data-act="select:${t.id}">${priority(t)}<code>${code(t)}</code><strong>${esc(t.title)}</strong>${t.pr ? ic([8, 9, 10].includes(t.id) ? "git-merge" : "git-pull-request") : ""}${avatar(t.who)}</button>`,
              )
              .join("")
        : "";
    })
    .join("")}</div><article>${detail(active)}</article></div>`;
}
function detail(t) {
  return `<div class="row meta"><code>${code(t)}</code>${tag(t)}<span class="spacer"></span>${btn("prev:" + t.id, "chevron-left", "", "icon", "Việc trước")}${btn("next:" + t.id, "chevron-right", "", "icon", "Việc tiếp theo")}</div>
 <h2>${esc(t.title)}</h2><p>${esc(t.desc)}</p>
 <dl><dt>Trạng thái</dt><dd class="row">${status(t.s)}${ic("chevron-down", 14)}<select data-task="${t.id}" aria-label="Chuyển trạng thái">${statuses.map((s, i) => `<option value="${i}" ${i === t.s ? "selected" : ""}>${s}</option>`).join("")}</select></dd>
 <dt>Phụ trách</dt><dd class="row">${avatar(t.who)}${names[t.who]}</dd><dt>Ưu tiên</dt><dd class="row">${priority(t)}${["", "Thấp", "Trung bình", "Cao"][t.priority]}</dd>
 <dt>Hạn hoàn thành</dt><dd>${t.day ? t.day + " tháng 12, 2026" : "Chưa đặt hạn"}</dd></dl>
 ${
   t.pr
     ? `<h3>Git & CI</h3><div class="git"><strong class="row">${ic([8, 9, 10].includes(t.id) ? "git-merge" : "git-pull-request")}#${t.pr} · ${[8, 9, 10].includes(t.id) ? "Đã hợp nhất" : "Đang mở"}</strong>
 <code>devflow/core · feature/${code(t)}</code>
 <div class="row ${t.id === 7 ? "bad" : "good"}">${ic(t.id === 7 ? "circle-x" : "circle-check")}${t.id === 7 ? "1 kiểm tra thất bại · build" : "Đạt 4/4 kiểm tra"}</div></div>`
     : ""
 }
 ${t.checks ? `<h3>Danh sách kiểm tra · ${t.checks}</h3><div class="meter"><i style="width:${(100 * t.checks[0]) / t.checks[2]}%"></i></div>` : ""}`;
}
function report(set) {
  return `<div class="report"><h2>Tiến độ Sprint 12</h2><p>${set.filter((t) => t.s === 3).length} trong ${set.length} công việc đã hoàn thành</p>${statuses
    .map((s, i) => {
      const n = set.filter((t) => t.s === i).length;
      return `<div class="row">${status(i)}<div class="meter"><i style="width:${(100 * n) / set.length}%"></i></div>${n}</div>`;
    })
    .join(
      "",
    )}<h3>CI cần xử lý</h3>${result(tasks.find((t) => t.id === 7))}</div>`;
}
const filters = {
  mine: "Việc của tôi",
  high: "Ưu tiên cao",
  bug: "Lỗi",
  pr: "Có pull request",
};
const filtered = () =>
  tasks.filter(
    (t) =>
      (page !== "mine" || !t.who) &&
      (!filter ||
        {
          mine: !t.who,
          high: t.priority === 3,
          bug: t.tag === "Bug",
          pr: t.pr,
        }[filter]),
  );
let welcome = params.get("screen") === "login",
  signup = false;
function landscape() {
  let seed = 729;
  const rand = () => (seed = (seed * 16807) % 2147483647) / 2147483647;
  let svg =
    '<svg viewBox="0 0 600 840" aria-hidden="true" preserveAspectRatio="xMidYMid slice"><defs><linearGradient id="sky" x2="0" y2="1"><stop stop-color="#112b39"/><stop offset=".6" stop-color="#4fafa3"/><stop offset=".74" stop-color="#bdedb7"/></linearGradient></defs><path fill="url(#sky)" d="M0 0H600V840H0Z"/>';
  for (let i = 0; i < 160; i++) {
    const x = rand() * 600,
      y = rand() * 396;
    svg +=
      '<path fill="#d4ffee" opacity="' +
      rand() +
      '" d="M' +
      x +
      " " +
      y +
      (i % 15 ? "h2v2h-2Z" : "h2v4h4v2h-4v4h-2v-4h-4v-2h4Z") +
      '"/>';
  }
  svg += '<circle cx="380" cy="366" r="84" fill="#eaffce"/>';
  for (let j = 0; j < 19; j++) {
    const x = rand() * 600 - 60,
      y = 280 + rand() * 165;
    svg +=
      '<path fill="#b9f5dc" opacity=".38" d="M' +
      x +
      " " +
      y +
      "h40v-4h30v-4h45v4h23v4h20v4H" +
      x +
      'Z"/>';
  }
  const ranges = [
    [335, 369, 315, 352, 402, 366, 443, 417, 461, 462, 453, 371, 345],
    [372, 424, 415, 432, 452, 482, 472, 490, 433, 405, 428, 377, 358],
    [390, 442, 435, 494, 536, 552, 528, 495, 470, 465, 460, 418, 390],
    [434, 492, 509, 572, 584, 590, 567, 575, 534, 495, 488, 484, 426],
    [506, 541, 567, 616, 605, 648, 685, 660, 624, 593, 560, 537, 474],
    [605, 596, 651, 653, 700, 721, 742, 700, 695, 676, 654, 647, 598],
  ];
  ranges.forEach((line, i) => {
    let path = "M0 840",
      trees = "";
    for (let x = 0; x < 600; x += 5) {
      const j = Math.floor(x / 50),
        r = (x % 50) / 50;
      const y =
        5 *
        Math.round(
          (line[j] * (1 - r) +
            line[j + 1] * r +
            Math.sin(x * 0.18) * 4 +
            rand() * 10) /
            5,
        );
      path += "V" + y + "h5";
      if (i >= 3 && rand() > 0.5) {
        const h = (i - 2) * (8 + rand() * 29);
        trees +=
          '<path transform="translate(' +
          x +
          " " +
          (y + 10) +
          ") scale(" +
          h / 60 +
          ')" d="M-13 0L-6 -16H-10L-4 -29H-7L0 -60L7 -29H4L10 -16H6L13 0Z"/>';
      }
    }
    svg +=
      '<g fill="' +
      ["#7bc3a3", "#479d8e", "#297d7d", "#155963", "#133b48", "#0e2633"][i] +
      '"><path d="' +
      path +
      'V840Z"/>' +
      trees +
      "</g>";
  });
  return svg + "</svg>";
}
function branches() {
  let lines = "";
  for (let i = 0; i < 25; i++) {
    const y = 100 + i * 24,
      d = (i % 6) * 36;
    lines +=
      '<path d="M-20 ' +
      y +
      "H" +
      (60 + d) +
      'c90 0 64 120 162 120h50c120 0 40 -240 210 -240h170" stroke="currentColor" fill="none" stroke-width="3"/>';
    if (i % 3 === 0)
      lines +=
        '<circle cx="' +
        (240 + d) +
        '" cy="' +
        (y + 120) +
        '" r="8" stroke="currentColor" stroke-width="3" fill="var(--bg)"/>';
  }
  return (
    '<svg viewBox="0 0 600 840" aria-hidden="true" preserveAspectRatio="xMidYMid slice">' +
    lines +
    "</svg>"
  );
}
function login() {
  const text = signup ? "Tạo tài khoản" : "Đăng nhập";
  return `<main class="auth"><div class="art">${split ? branches() : landscape()}</div><section class="access">
 <div class="authnav">${brand}${tools()}</div>
 <div class="fields"><h1>${text}</h1>
 <p>${signup ? "Đã có tài khoản?" : "Chưa có tài khoản?"} ${btn("signup", "", signup ? "Đăng nhập" : "Tạo tài khoản", "link")}</p>
 ${btn("enter", "git-branch", "Tiếp tục với GitHub", "oauth")}<div class="or">hoặc</div>
 ${signup ? '<label>Họ và tên<input readonly value="An Nguyễn"></label>' : ""}
 <label>Email<input readonly value="an@example.com"></label>
 <div class="row"><label for="password">Mật khẩu</label><div class="spacer"></div>${signup ? "" : btn("forgot", "", "Quên mật khẩu?", "link")}</div>
 <input readonly id="password" type="password" autocomplete="off" value="demo-only">
 ${btn("enter", "", text + ic("arrow-right"), "primary")}
 <p class="privacy">Bản xem thử dùng dữ liệu mẫu.</p></div>
 ${btn("enter", "arrow-left", "Quay lại bảng", "return")}</section></main>`;
}

function render() {
  document.title =
    "DevFlow · " +
    (welcome
      ? signup
        ? "Tạo tài khoản"
        : "Đăng nhập"
      : "Nền tảng thanh toán");
  document.documentElement.className =
    (variant === "c" ? "a b hybrid" : variant) + (dark ? " dark" : "");
  if (welcome) {
    root.innerHTML = login();
    return;
  }
  const set = filtered(),
    title = {
      project: "Nền tảng thanh toán",
      mine: "Việc của tôi",
      report: "Báo cáo",
    }[page];
  root.innerHTML = `${nav()}<main><header>${btn("menu", "menu", "", "icon mobile", "Điều hướng")}${brand}<div class="crumb">Core Engineering ${ic("chevron-right", 13)} <b>Thanh toán</b></div>${tools()}</header>
 <div class="body"><div class="head"><div><div class="eyebrow">${ic("layers", 15)} Core Engineering &nbsp; / &nbsp; Sprint 12</div><h1>${title}</h1></div><div class="spacer"></div>
 <button class="team" data-act="team" aria-label="Danh sách thành viên">${names.map((_, i) => avatar(i)).join("")}</button>
 ${page === "report" ? btn("project", "arrow-left", "Về bảng") : btn("new:0", "plus", "<span>Thêm việc</span>", "primary", "Thêm việc")}</div>
 ${
   page === "report"
     ? report(tasks)
     : `<div class="bar"><div class="row views">${btn("board", "columns-3", "Bảng", view === "board" ? "active" : "")}${btn("list", "list", "Danh sách", view === "list" ? "active" : "")}</div>
 <div class="spacer"></div>${btn("search", "search", "", "icon", "Tìm kiếm công việc")}${btn("filter", "list-filter", "Lọc" + (filter ? " (1)" : ""), filter ? "on" : "")}${btn("sort", "arrow-down-wide-narrow", "", "icon", "Sắp xếp")}</div>
 ${filter ? btn("clear", "x", filters[filter], "chip") : ""}
 ${!set.length ? `<div class="empty">Không có việc phù hợp.${btn("clear", "", "Xóa bộ lọc", "primary")}</div>` : view === "board" ? board(set) : list(set)}`
 }
 </div></main>`;
}
function show(title, html, wide = false) {
  dlg.className = wide ? "drawer" : "";
  dlg.setAttribute("aria-label", title);
  dlg.innerHTML = `<div class="row dialoghead"><strong>${title}</strong><span class="spacer"></span>${btn("close", "x", "", "icon", "Đóng")}</div>${html}`;
  if (!dlg.open) dlg.showModal();
  dlg.scrollTop = 0;
  dlg.querySelector("input,button")?.focus();
  dlg.querySelector("input")?.focus();
}
const result = (t) =>
  btn(
    "open:" + t.id,
    "",
    "<code>" + code(t) + "</code>" + esc(t.title) + ic("chevron-right"),
    "result",
  );
const search = (q) => {
  const normalize = (s) =>
    s
      .normalize("NFD")
      .replace(/\p{Mark}/gu, "")
      .toLowerCase()
      .replaceAll("đ", "d");
  const matches = tasks.filter((t) =>
    normalize(code(t) + " " + t.title).includes(normalize(q.trim())),
  );
  document.querySelector("#results").innerHTML =
    matches.map(result).join("") ||
    "<p>Không tìm thấy. Thử mã hoặc từ khóa khác.</p>";
};
let timeout;
function toast(msg) {
  const el = document.querySelector("#notice");
  el.textContent = msg;
  clearTimeout(timeout);
  timeout = setTimeout(() => (el.textContent = ""), 2200);
}
function create(s) {
  show(
    "Thêm việc",
    `<form><label>Tiêu đề<input required maxlength="150" name="title" placeholder="Bạn cần làm gì?" autocomplete="off"></label><label>Trạng thái<select name="s">${statuses.map((n, i) => `<option value="${i}" ${s === i ? "selected" : ""}>${n}</option>`).join("")}</select></label><label>Phụ trách<select name="who">${names.map((n, i) => `<option value="${i}">${n}</option>`).join("")}</select></label><button type="submit" class="primary">Tạo công việc</button></form>`,
  );
  dlg.querySelector("form").onsubmit = (e) => {
    e.preventDefault();
    const data = new FormData(e.target),
      title = data.get("title").trim();
    if (!title) {
      dlg.querySelector("input").focus();
      return;
    }
    const t = {
      id: tasks.length + 1,
      title,
      s: +data.get("s"),
      who: +data.get("who"),
      tag: "Task",
      priority: 2,
      desc: "Chưa có mô tả.",
    };
    tasks.unshift(t);
    sort();
    lane = t.s;
    selected = t.id;
    filter = "";
    page = "project";
    dlg.close();
    render();
    focusAction("open:" + t.id, "select:" + t.id);
    toast("Đã tạo " + code(t));
  };
}
function openTask(t) {
  selected = t.id;
  show("Chi tiết công việc", detail(t), true);
}
const mobile = () => matchMedia("(max-width: 760px)").matches;
let order = "id";
function sort() {
  tasks.sort((a, b) =>
    order === "priority"
      ? b.priority - a.priority || a.id - b.id
      : order === "day"
        ? (a.day || 99) - (b.day || 99)
        : a.id - b.id,
  );
}
function act(action) {
  const [cmd, val] = action.split(":"),
    id = +val;
  if (cmd === "open") return openTask(tasks.find((t) => t.id === id));
  if (cmd === "prev" || cmd === "next") {
    const items = dlg.open
      ? tasks
      : statuses.flatMap((_, i) => filtered().filter((t) => t.s === i));
    const t =
      items[
        (items.findIndex((t) => t.id === id) +
          (cmd === "next" ? 1 : -1) +
          items.length) %
          items.length
      ];
    if (dlg.open) return openTask(t);
    selected = t.id;
    render();
    document
      .querySelector('article [data-act^="' + cmd + ':"]')
      ?.focus({ preventScroll: true });
    document.querySelector(".selected")?.scrollIntoView({ block: "nearest" });
    return;
  }
  dlg.close();
  switch (cmd) {
    case "close":
      return;
    case "enter":
      welcome = false;
      break;
    case "login":
      welcome = true;
      signup = false;
      break;
    case "signup":
      signup = !signup;
      break;
    case "forgot":
      return show(
        "Quên mật khẩu",
        "<p>Chúng tôi đã mô phỏng bước gửi hướng dẫn đến an@example.com. Không có email nào được gửi.</p>" +
          btn("close", "", "Về đăng nhập", "primary"),
      );
    case "a":
    case "b":
    case "c":
      variant = cmd;
      split = cmd !== "a";
      dark = !split;
      view = split ? "list" : "board";
      page = "project";
      filter = "";
      selected = 6;
      lane = 1;
      break;
    case "theme":
      dark = !dark;
      break;
    case "menu":
      return show("DevFlow", nav());
    case "mine":
    case "project":
    case "report":
      page = cmd;
      filter = "";
      lane = cmd === "mine" ? 0 : 1;
      break;
    case "search":
      show(
        "Tìm công việc",
        '<input aria-label="Tìm công việc" placeholder="Nhập mã hoặc tiêu đề…"><div id="results"></div>',
      );
      search("");
      dlg.querySelector("input").oninput = (e) => search(e.target.value);
      return;
    case "inbox":
      return show(
        "Hộp thư",
        "<p>Minh Anh yêu cầu bạn duyệt PR #148</p>" +
          result(tasks.find((t) => t.id === 6)) +
          "<p>Kiểm tra CI thất bại trên PR #147</p>" +
          result(tasks.find((t) => t.id === 7)),
      );
    case "team":
      return show(
        "Core Engineering",
        names
          .map((n, i) => '<div class="person row">' + avatar(i) + n + "</div>")
          .join(""),
      );
    case "board":
    case "list":
      view = cmd;
      break;
    case "lane":
      lane = id;
      break;
    case "new":
      return create(id);
    case "filter":
      return show(
        "Lọc công việc",
        Object.entries({ all: "Tất cả", ...filters })
          .map(([k, v]) =>
            btn(
              "apply:" + k,
              k === (filter || "all") ? "check" : "circle-dashed",
              v,
              "result",
            ),
          )
          .join(""),
      );
    case "apply":
      filter = val === "all" ? "" : val;
      lane = filtered()[0]?.s || 0;
      break;
    case "clear":
      filter = "";
      break;
    case "sort":
      return show(
        "Sắp xếp",
        Object.entries({
          id: "Mã công việc",
          priority: "Ưu tiên cao trước",
          day: "Gần đến hạn trước",
        })
          .map(([k, v]) =>
            btn(
              "order:" + k,
              k === order ? "check" : "circle-dashed",
              v,
              "result",
            ),
          )
          .join(""),
      );
    case "order":
      order = val;
      sort();
      break;
    case "select":
      selected = id;
      if (mobile()) return openTask(tasks.find((t) => t.id === id));
      break;
  }
  if (
    location.protocol !== "file:" &&
    ["a", "b", "c", "theme", "login", "enter"].includes(cmd)
  )
    history.replaceState(
      null,
      "",
      "?v=" +
        variant +
        "&dark=" +
        Number(dark) +
        (welcome ? "&screen=login" : ""),
    );
  render();
}
function focusAction(...actions) {
  for (const action of actions) {
    const button = [
      ...root.querySelectorAll('[data-act="' + action + '"]'),
    ].find((el) => el.getClientRects().length);
    if (button) {
      button.focus({ preventScroll: true });
      return;
    }
  }
}
let returnAction;
dlg.addEventListener("close", () => {
  if (!dlg.open && document.activeElement === document.body)
    focusAction(returnAction, "menu", "search");
});
document.addEventListener("click", (e) => {
  const button = e.target.closest("[data-act]");
  if (button) {
    const action = button.dataset.act;
    if (!dlg.open) returnAction = action;
    act(action);
    if (!dlg.open && document.activeElement === document.body)
      focusAction(action, returnAction, "menu", "search");
  } else if (e.target === dlg) {
    const r = dlg.getBoundingClientRect();
    if (
      e.clientX < r.left ||
      e.clientX > r.right ||
      e.clientY < r.top ||
      e.clientY > r.bottom
    )
      dlg.close();
  }
});
document.addEventListener("change", (e) => {
  if (!e.target.dataset.task) return;
  const t = tasks.find((t) => t.id === +e.target.dataset.task);
  lane = t.s = +e.target.value;
  render();
  returnAction = view === "board" ? "open:" + t.id : "select:" + t.id;
  if (dlg.open) openTask(t);
  document
    .querySelector((dlg.open ? "dialog " : "article ") + "select")
    ?.focus();
  toast(code(t) + " → " + statuses[t.s]);
});
document.addEventListener("keydown", (e) => {
  if (
    !welcome &&
    !dlg.open &&
    (e.metaKey || e.ctrlKey) &&
    e.key.toLowerCase() === "k"
  ) {
    e.preventDefault();
    returnAction = document.activeElement.dataset.act || "search";
    act("search");
  }
  if (
    e.key === "Enter" &&
    e.target.matches("dialog input") &&
    document.querySelector("#results")
  ) {
    e.preventDefault();
    document.querySelector("#results button")?.click();
  }
});
render();
