package io.devflow.ai.internal.ask;

import io.devflow.ai.api.ProjectFilter;
import io.devflow.board.api.ProjectFacts;
import io.devflow.gitci.api.TaskGitCiSummary;
import io.devflow.gitci.api.TaskGitPrSummary;
import io.devflow.gitci.api.TaskGitSummary;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** The project of the approved wireframe: 16 tasks, four people of whom two are called Bảo, on 1 January 2027. */
final class Sample {
    static final ZoneId ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    static final Instant NOW = Instant.parse("2027-01-01T03:00:00Z");

    static final UUID MINH_ANH = id("Minh Anh");
    static final UUID QUOC_BAO = id("Quốc Bảo");
    static final UUID GIA_BAO = id("Gia Bảo");
    static final UUID THU_HA = id("Thu Hà");
    static final UUID SHOP = id("FreshCart");
    static final UUID INFRA = id("Hạ tầng");
    static final UUID WORKSPACE = id("Workspace");
    static final UUID SPRINT_4 = id("Sprint 4");
    static final UUID SPRINT_5 = id("Sprint 5");

    final Map<UUID, String> names = new LinkedHashMap<>();
    final List<ProjectFacts.Board> boards = new ArrayList<>();
    final List<ProjectFacts.Sprint> sprints = new ArrayList<>();
    final List<ProjectFacts.Task> tasks = new ArrayList<>();
    final List<ProjectFacts.Change> changes = new ArrayList<>();
    Map<UUID, TaskGitSummary> git = new HashMap<>();
    UUID caller = MINH_ANH;
    UUID scope = SHOP;

    static UUID id(String name) {
        return UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8));
    }

    static Sample empty() {
        var sample = new Sample();
        for (String name : List.of("Minh Anh", "Quốc Bảo", "Gia Bảo", "Thu Hà")) {
            sample.names.put(id(name), name);
        }
        sample.boards.add(new ProjectFacts.Board(SHOP, "FreshCart"));
        sample.boards.add(new ProjectFacts.Board(INFRA, "Hạ tầng"));
        return sample;
    }

    static Sample project() {
        var s = empty();
        s.sprint("Sprint 4", SHOP, "ACTIVE", "2026-12-21", "2027-01-03");
        s.sprint("Sprint 5", SHOP, "PLANNED", "2027-01-04", "2027-01-17");
        s.task("T-007", "Khung giờ giao hàng sai khi qua nửa đêm", QUOC_BAO, "IN_PROGRESS", "HIGH", "2026-12-30",
                SPRINT_4, 5);
        s.task("T-013", "Gửi email khi đơn đổi trạng thái", MINH_ANH, "IN_PROGRESS", "HIGH", "2026-12-30", SPRINT_4,
                3);
        s.task("T-017", "Thanh toán VNPay", MINH_ANH, "IN_PROGRESS", "HIGH", "2027-01-03", SPRINT_4, 8);
        s.task("T-018", "Hoàn tiền đơn VNPay", MINH_ANH, "TODO", "HIGH", "2027-01-03", SPRINT_4, 5, "T-017");
        s.task("T-011", "Đồng bộ tồn kho", THU_HA, "IN_REVIEW", "HIGH", "2027-01-02", SPRINT_4, 3);
        s.task("T-009", "Tích điểm thành viên", MINH_ANH, "IN_REVIEW", "MEDIUM", "2027-01-02", SPRINT_4, 3);
        s.task("T-020", "Mã giảm giá", GIA_BAO, "IN_REVIEW", "MEDIUM", "2027-01-02", SPRINT_4, 3);
        s.task("T-015", "Báo cáo doanh thu", THU_HA, "TODO", "MEDIUM", "2027-01-10", SPRINT_5, 5);
        s.task("T-014", "Tìm kiếm không dấu", null, "TODO", "MEDIUM", null, SPRINT_5, 3);
        s.task("T-010", "Trang quản lý kho", QUOC_BAO, "TODO", "LOW", null, null, 5);
        s.task("T-016", "Nhập hàng từ Excel", null, "TODO", "LOW", null, null, 3);
        s.task("T-012", "Đăng nhập bằng Google", THU_HA, "DONE", "MEDIUM", "2026-12-30", SPRINT_4, 3);
        s.task("T-005", "Lưu giỏ hàng", GIA_BAO, "DONE", "HIGH", "2026-12-29", SPRINT_4, 5);
        s.task("T-004", "Sửa ảnh sản phẩm bị vỡ", QUOC_BAO, "DONE", "LOW", "2026-12-28", SPRINT_4, 2);
        s.board = INFRA;
        s.task("T-021", "Sao lưu cơ sở dữ liệu hằng ngày", QUOC_BAO, "TODO", "HIGH", "2026-12-31", null, 3);
        s.task("T-022", "Nâng cấp máy chủ", THU_HA, "IN_PROGRESS", "MEDIUM", "2027-01-05", null, 5);
        s.board = SHOP;
        s.git("T-007", 8, "FAILED", "2026-12-31T09:40:00Z", false);
        s.git("T-017", 12, "SUCCESS", "2026-12-31T08:00:00Z", false);
        s.git("T-011", 11, "SUCCESS", "2026-12-31T08:00:00Z", false);
        s.git("T-009", 9, "SUCCESS", "2026-12-31T08:00:00Z", false);
        s.git("T-020", 13, "SUCCESS", "2026-12-31T08:00:00Z", false);
        s.move("T-009", "IN_PROGRESS", "IN_REVIEW", "2026-12-31T07:05:00Z");
        s.change("T-018", "LINK_CREATED", null, null, List.of("links"), "2026-12-31T02:20:00Z");
        s.move("T-012", "IN_REVIEW", "DONE", "2026-12-30T08:00:00Z");
        s.move("T-005", "IN_REVIEW", "DONE", "2026-12-29T09:00:00Z");
        s.change("T-017", "UPDATE", null, null, List.of("dueDate"), "2026-12-29T03:00:00Z");
        s.move("T-004", "IN_REVIEW", "DONE", "2026-12-28T08:00:00Z");
        return s;
    }

    private UUID board = SHOP;

    AskFacts facts() {
        return facts(NOW);
    }

    AskFacts facts(Instant now) {
        return new AskFacts(new ProjectFacts(tasks.size(), boards, sprints, tasks, changes), git, names, caller, scope,
                WORKSPACE, now, ZONE);
    }

    void sprint(String name, UUID boardId, String status, String start, String end) {
        sprints.add(new ProjectFacts.Sprint(id(boardId.equals(SHOP) ? name : name + boardId), boardId, name, status,
                LocalDate.parse(start), LocalDate.parse(end)));
    }

    /** Due at 17:00 local time. A finished task became done at 15:00 on its due date. */
    void task(String key, String title, UUID assignee, String status, String priority, String due, UUID sprint,
            Integer points, String... blockers) {
        Instant dueAt = due == null ? null : Instant.parse(due + "T10:00:00Z");
        add(new ProjectFacts.Task(id(key), key, title, board, status, assignee == null ? List.of() : List.of(assignee),
                dueAt, priority, points, sprint,
                "DONE".equals(status) && dueAt != null ? dueAt.minusSeconds(7_200) : null, List.of(),
                Arrays.stream(blockers).map(one -> new ProjectFacts.Blocker(id(one), one)).toList()));
    }

    void add(ProjectFacts.Task task) {
        tasks.add(task);
    }

    void label(String key, String... labels) {
        tasks.replaceAll(t -> !key.equals(t.key()) ? t : new ProjectFacts.Task(t.id(), t.key(), t.title(), t.boardId(),
                t.status(), t.assigneeIds(), t.dueAt(), t.priority(), t.points(), t.sprintId(), t.completedAt(),
                List.of(labels), t.blockers()));
    }

    void git(String key, int pr, String ci, String finishedAt, boolean stale) {
        git.put(id(key), new TaskGitSummary(id(key), 1, null, 1, 1,
                new TaskGitPrSummary(pr, "PR", "OPEN", null, "branch", null, "repo"),
                new TaskGitCiSummary(ci, null, 0, "1", 1, "sha", "repo", null,
                        finishedAt == null ? null : Instant.parse(finishedAt), stale)));
    }

    void move(String key, String from, String to, String at) {
        change(key, "MOVE", from, to, List.of("columnId"), at);
    }

    void change(String key, String action, String from, String to, List<String> fields, String at) {
        changes.add(new ProjectFacts.Change(UUID.randomUUID(), id(key), action, from, to, fields, Instant.parse(at)));
    }

    /**
     * A filter from {@code field=value} pairs separated by commas. People and sprints are written by name:
     * {@code assignee=Quốc Bảo, sprint=Sprint 4}.
     */
    static ProjectFilter filter(String conditions) {
        var fields = new LinkedHashMap<String, String>();
        for (String condition : conditions.split(",")) {
            if (!condition.isBlank()) {
                String[] pair = condition.strip().split("=", 2);
                boolean named = List.of("assignee", "sprint").contains(pair[0]) && !pair[1].equals("none");
                fields.put(pair[0], named ? id(pair[1]).toString() : pair[1]);
            }
        }
        return FilterFields.toFilter(fields);
    }

    static List<String> keys(ProjectFilter filter, AskFacts facts) {
        return FilterEngine.match(filter, facts).stream().map(ProjectFacts.Task::key).toList();
    }
}
