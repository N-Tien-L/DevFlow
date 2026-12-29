package io.devflow.board.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.security.JwtTokenProvider;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = {
        "devflow.board.rate-limit.capacity=8", "devflow.board.archive.rate-limit.capacity=4"
})
@AutoConfigureMockMvc
class CardArchiveCommentH2IntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired JwtTokenProvider tokens;
    @Autowired ObjectMapper json;
    @Autowired io.micrometer.core.instrument.MeterRegistry meters;
    private UUID workspace;
    private UUID owner;
    private UUID member;
    private UUID board;
    private UUID column;

    @BeforeEach
    void fixture() {
        owner = insertUser();
        member = insertUser();
        workspace = UUID.randomUUID();
        board = UUID.randomUUID();
        column = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO workspaces(id,name,slug,owner_id,created_at,updated_at)
                VALUES (?,'Card workspace',?,?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
                """, workspace, "cards-" + workspace, owner);
        for (var user : java.util.List.of(owner, member)) {
            jdbc.update("""
                    INSERT INTO workspace_members(id,workspace_id,user_id,role,created_at,updated_at)
                    VALUES (?,?,?,?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
                    """, UUID.randomUUID(), workspace, user, user.equals(owner) ? "OWNER" : "MEMBER");
        }
        jdbc.update("""
                INSERT INTO boards(id,workspace_id,name,is_archived,created_at,updated_at)
                VALUES (?,?,'Board',false,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
                """, board, workspace);
        jdbc.update("""
                INSERT INTO columns(id,board_id,name,position,status_category,created_at,updated_at)
                VALUES (?,?,'Todo',0,'TODO',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
                """, column, board);
    }

    @Test
    void membersSeeStableArchivePagesAndRetryUntilTheirMutationBudgetIsExhausted() throws Exception {
        UUID first = insertTask(0);
        UUID last = insertTask(1);
        String actor = bearer(member);
        String firstEtag = archive(actor, first, taskTag(first, 0));
        archive(actor, last, taskTag(last, 1));
        jdbc.update("UPDATE tasks SET archived_at=TIMESTAMP '2026-12-12 00:00:00' WHERE column_id=?", column);
        String drawer = "/api/v1/boards/" + board + "/tasks/archived";
        UUID low = first.toString().compareTo(last.toString()) < 0 ? first : last;
        UUID high = low.equals(first) ? last : first;
        for (int page = 0; page < 2; page++) {
            mvc.perform(get(drawer).header("Authorization", actor).param("page", String.valueOf(page)).param("size", "1"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].id").value((page == 0 ? low : high).toString()))
                    .andExpect(jsonPath("$.totalPages").value(2));
        }
        mvc.perform(get("/api/v1/columns/{id}/tasks", column).header("Authorization", actor))
                .andExpect(jsonPath("$.totalElements").value(0));
        mvc.perform(delete("/api/v1/columns/{id}", column).header("Authorization", bearer(owner)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("COLUMN_NOT_EMPTY"));
        jdbc.update("UPDATE boards SET is_archived=true WHERE id=?", board);
        mvc.perform(get(drawer).header("Authorization", actor)).andExpect(jsonPath("$.restoreAllowed").value(false));
        mvc.perform(delete("/api/v1/tasks/{id}/archive", first).header("Authorization", actor)
                        .header("If-Match", firstEtag))
                .andExpect(status().isConflict());
        jdbc.update("UPDATE boards SET is_archived=false WHERE id=?", board);
        for (int attempt = 0; attempt < 5; attempt++) {
            assertThat(archive(actor, first, taskTag(first, 0))).isEqualTo(firstEtag);
        }
        mvc.perform(delete("/api/v1/tasks/{id}/archive", first).header("Authorization", actor)
                        .header("If-Match", firstEtag))
                .andExpect(status().isTooManyRequests()).andExpect(header().exists("Retry-After"));
        mvc.perform(get(drawer).header("Authorization", actor)).andExpect(jsonPath("$.totalElements").value(2));
        mvc.perform(get(drawer).header("Authorization", actor))
                .andExpect(status().isTooManyRequests()).andExpect(header().exists("Retry-After"));
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM board_audit_events WHERE resource_id=? AND action='ARCHIVE'
                """, Long.class, first)).isEqualTo(1L);
    }

    @Test
    void archiveScopesDetailAndChecksPreconditionsOnlyAfterMembership() throws Exception {
        UUID card = insertTask(0);
        UUID remaining = insertTask(1);
        String path = "/api/v1/tasks/" + card;
        String membership = bearer(member);
        String outsider = bearer(insertUser());
        mvc.perform(put(path + "/archive").header("Authorization", outsider)).andExpect(status().isNotFound());
        mvc.perform(put(path + "/archive").header("Authorization", membership)).andExpect(status().isPreconditionRequired());
        mvc.perform(put(path + "/archive").header("Authorization", membership).header("If-Match", "*"))
                .andExpect(status().isBadRequest());
        mvc.perform(put(path + "/archive").header("Authorization", membership).header("If-Match", taskTag(card, 5)))
                .andExpect(status().isPreconditionFailed());
        String archived = archive(membership, card, taskTag(card, 0));
        mvc.perform(get(path).header("Authorization", outsider)).andExpect(status().isNotFound());
        mvc.perform(get(path).header("Authorization", membership))
                .andExpect(status().isOk()).andExpect(jsonPath("$.archived").value(true));
        mvc.perform(delete(path + "/archive").header("Authorization", membership).header("If-Match", archived))
                .andExpect(status().isOk()).andExpect(jsonPath("$.archived").value(false))
                .andExpect(jsonPath("$.position").value(1));
        assertThat(jdbc.queryForObject("SELECT position FROM tasks WHERE id=?", Integer.class, remaining)).isZero();
    }

    @Test
    void commentEditsUseAnIndependentVersionAndOnlyCurrentMembersCanModerate() throws Exception {
        UUID card = insertTask(0);
        String list = "/api/v1/tasks/" + card + "/comments";
        var original = mvc.perform(post(list).header("Authorization", bearer(member))
                        .contentType("application/json").content("{\"content\":\"Original\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse();
        String path = list + "/" + json.readTree(original.getContentAsString()).get("id").asText();
        String tag = original.getHeader("ETag");
        jdbc.update("UPDATE tasks SET version=15 WHERE id=?", card);
        mvc.perform(patch(path).header("Authorization", bearer(member)).header("If-Match", tag)
                        .contentType("application/json").content("{\"content\":\"  Original  \"}"))
                .andExpect(status().isOk()).andExpect(header().string("ETag", tag))
                .andExpect(jsonPath("$.editedAt").isEmpty());
        mvc.perform(patch(path).header("Authorization", bearer(member))
                        .contentType("application/json").content("{\"content\":\"Changed\"}"))
                .andExpect(status().isPreconditionRequired());
        var changed = mvc.perform(patch(path).header("Authorization", bearer(member)).header("If-Match", tag)
                        .contentType("application/json").content("{\"content\":\"Changed\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.editedAt").isString()).andReturn().getResponse();
        mvc.perform(delete(path).header("Authorization", bearer(owner)).header("If-Match", changed.getHeader("ETag")))
                .andExpect(status().isNoContent());
        var another = mvc.perform(post(list).header("Authorization", bearer(member))
                        .contentType("application/json").content("{\"content\":\"Another\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse();
        String anotherPath = list + "/" + json.readTree(another.getContentAsString()).get("id").asText();
        mvc.perform(delete(anotherPath).header("Authorization", bearer(member)).header("If-Match", another.getHeader("ETag")))
                .andExpect(status().isNoContent());
        jdbc.update("DELETE FROM workspace_members WHERE workspace_id=? AND user_id=?", workspace, member);
        mvc.perform(patch(path).header("Authorization", bearer(member)).header("If-Match", tag)
                        .contentType("application/json").content("{\"content\":\"Hidden\"}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void commentModerationIsTaskScopedAndValidatesTextAndStrongTags() throws Exception {
        UUID card = insertTask(0);
        UUID different = insertTask(1);
        String list = "/api/v1/tasks/" + card + "/comments";
        var original = mvc.perform(post(list).header("Authorization", bearer(owner))
                        .contentType("application/json").content("{\"content\":\"Original\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse();
        String id = json.readTree(original.getContentAsString()).get("id").asText();
        String path = list + "/" + id;
        String tag = original.getHeader("ETag");
        mvc.perform(delete("/api/v1/tasks/{card}/comments/{id}", different, id)
                        .header("Authorization", bearer(owner)).header("If-Match", tag))
                .andExpect(status().isNotFound());
        mvc.perform(delete(path).header("Authorization", bearer(owner)).header("If-Match", "*"))
                .andExpect(status().isBadRequest());
        mvc.perform(patch(path).header("Authorization", bearer(owner)).header("If-Match", tag)
                        .contentType("application/json").content("{\"content\":\" \u200B \"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(patch(path).header("Authorization", bearer(owner)).header("If-Match", tag)
                        .contentType("application/json").content(json.writeValueAsString(java.util.Map.of("content", "x".repeat(5001)))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("COMMENT_TOO_LONG"));
        jdbc.update("UPDATE workspace_members SET role='ADMIN' WHERE workspace_id=? AND user_id=?", workspace, member);
        mvc.perform(patch(path).header("Authorization", bearer(member)).header("If-Match", tag)
                        .contentType("application/json").content("{\"content\":\"Moderator edit\"}"))
                .andExpect(status().isForbidden());
        jdbc.update("UPDATE workspace_members SET role='MEMBER' WHERE workspace_id=? AND user_id=?", workspace, member);
        mvc.perform(delete(path).header("Authorization", bearer(member)).header("If-Match", tag))
                .andExpect(status().isForbidden());
        jdbc.update("UPDATE workspace_members SET role='ADMIN' WHERE workspace_id=? AND user_id=?", workspace, member);
        mvc.perform(delete(path).header("Authorization", bearer(member)).header("If-Match", tag))
                .andExpect(status().isNoContent());
        assertThat(jdbc.queryForMap("""
                SELECT action, resource_type, changed_fields, comment_operation FROM board_audit_events WHERE comment_id=?
                """, UUID.fromString(id))).containsEntry("action", "UPDATE").containsEntry("resource_type", "TASK")
                .containsEntry("comment_operation", "DELETE").doesNotContainValue("Original");
    }

    @Test
    void rejectsExcessiveArchiveOffsets() throws Exception {
        mvc.perform(get("/api/v1/boards/{id}/tasks/archived", board).header("Authorization", bearer(member))
                        .param("size", "100").param("page", "101"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_PAGE"));
    }

    @Test
    void commentTextIsStoredAsTypedAndInvisibleTextIsBlank() throws Exception {
        String list = "/api/v1/tasks/" + insertTask(0) + "/comments";
        String actor = bearer(member);
        String whitespace = json.writeValueAsString(java.util.Map.of("content", "\u00A0\u2003\u200B\n"));
        mvc.perform(post(list).header("Authorization", actor).contentType("application/json").content(whitespace))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("COMMENT_REQUIRED"));
        String typed = "Build & review List<String>\nif a < b && c > d, keep &amp; and <b>tags</b>";
        var created = mvc.perform(post(list).header("Authorization", actor).contentType("application/json")
                        .content(json.writeValueAsString(java.util.Map.of("content", "  " + typed + "\r\n"))))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.content").value(typed))
                .andReturn().getResponse();
        mvc.perform(get(list).header("Authorization", actor))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].content").value(typed));
        String path = list + "/" + json.readTree(created.getContentAsString()).get("id").asText();
        mvc.perform(patch(path).header("Authorization", actor).header("If-Match", created.getHeader("ETag"))
                        .contentType("application/json").content(whitespace))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("COMMENT_REQUIRED"));
        mvc.perform(patch(path).header("Authorization", actor).header("If-Match", created.getHeader("ETag"))
                        .contentType("application/json").content(json.writeValueAsString(java.util.Map.of("content", typed))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.editedAt").isEmpty());
    }

    @Test
    void distinguishesCommittedMutationMetricsFromSuccessfulNoOps() throws Exception {
        UUID card = insertTask(0);
        String actor = bearer(member);
        String path = "/api/v1/tasks/" + card;
        double[] before = {
                mutations("archive", "changed"), mutations("archive", "no_op"),
                mutations("restore", "changed"), mutations("restore", "no_op"),
                mutations("edit", "changed"), mutations("edit", "no_op"), mutations("delete", "changed")
        };
        String archiveTag = archive(actor, card, taskTag(card, 0));
        archive(actor, card, taskTag(card, 0));
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(delete(path + "/archive").header("Authorization", actor).header("If-Match", archiveTag))
                    .andExpect(status().isOk());
        }
        var original = mvc.perform(post(path + "/comments").header("Authorization", actor).contentType("application/json")
                        .content("{\"content\":\"Original\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse();
        String commentPath = path + "/comments/" + json.readTree(original.getContentAsString()).get("id").asText();
        var changed = mvc.perform(patch(commentPath).header("Authorization", actor)
                        .header("If-Match", original.getHeader("ETag")).contentType("application/json")
                        .content("{\"content\":\"Changed\"}"))
                .andExpect(status().isOk()).andReturn().getResponse();
        mvc.perform(patch(commentPath).header("Authorization", actor)
                        .header("If-Match", changed.getHeader("ETag")).contentType("application/json")
                        .content("{\"content\":\"Changed\"}"))
                .andExpect(status().isOk());
        mvc.perform(delete(commentPath).header("Authorization", actor).header("If-Match", changed.getHeader("ETag")))
                .andExpect(status().isNoContent());
        assertThat(mutations("archive", "changed")).isEqualTo(before[0] + 1);
        assertThat(mutations("archive", "no_op")).isEqualTo(before[1] + 1);
        assertThat(mutations("restore", "changed")).isEqualTo(before[2] + 1);
        assertThat(mutations("restore", "no_op")).isEqualTo(before[3] + 1);
        assertThat(mutations("edit", "changed")).isEqualTo(before[4] + 1);
        assertThat(mutations("edit", "no_op")).isEqualTo(before[5] + 1);
        assertThat(mutations("delete", "changed")).isEqualTo(before[6] + 1);
    }

    private double mutations(String operation, String outcome) {
        var counter = meters.find("devflow.board.task.mutations").tags("operation", operation, "outcome", outcome).counter();
        return counter == null ? 0 : counter.count();
    }

    private String archive(String actor, UUID task, String tag) throws Exception {
        return mvc.perform(put("/api/v1/tasks/{id}/archive", task).header("Authorization", actor).header("If-Match", tag))
                .andExpect(status().isOk()).andReturn().getResponse().getHeader("ETag");
    }

    private UUID insertUser() {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users(id,email,password_hash,full_name,status,created_at,updated_at)
                VALUES (?,?,'test-hash','Fixture','ACTIVE',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
                """, id, id + "@devflow.test");
        return id;
    }

    private UUID insertTask(int position) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO tasks(id,column_id,title,position,priority,version,created_at,updated_at)
                VALUES (?,?,'Card',?,'MEDIUM',0,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
                """, id, column, position);
        jdbc.update("UPDATE tasks SET task_number=? WHERE id=?", position + 1, id);
        return id;
    }

    private String bearer(UUID user) {
        return "Bearer " + tokens.generateAccessToken(user, user + "@devflow.test");
    }

    private static String taskTag(UUID task, int version) {
        return "\"task-" + task + "-v" + version + "\"";
    }
}
