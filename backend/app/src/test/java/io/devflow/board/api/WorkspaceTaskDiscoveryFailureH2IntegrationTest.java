package io.devflow.board.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.devflow.auth.api.AuthApi;
import io.devflow.auth.api.WorkspaceSummary;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.board.internal.BoardApiException;
import io.devflow.board.internal.WorkspaceMembershipPermissionService;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = {
        "devflow.board.discovery.rate-limit.capacity=100"
})
@AutoConfigureMockMvc
class WorkspaceTaskDiscoveryFailureH2IntegrationTest {

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired JwtTokenProvider tokens;
    @MockitoSpyBean AuthApi authApi;
    @MockitoSpyBean WorkspaceMembershipPermissionService membership;

    private UUID member;

    @BeforeEach
    void fixture() {
        member = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users(id,email,password_hash,full_name,status,created_at,updated_at)
                VALUES (?,?,'test-hash','Failure fixture','ACTIVE',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
                """, member, member + "@devflow.test");
    }

    @Test
    void searchFailsClosedWhenMembershipCannotBeResolved() throws Exception {
        doThrow(BoardApiException.unavailable()).when(membership).isMember(any(), any());
        mvc.perform(get("/api/v1/workspaces/{id}/tasks/search", UUID.randomUUID())
                        .header("Authorization", bearer()).param("q", "needle"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("PERMISSION_CHECK_UNAVAILABLE"));
    }

    @Test
    void myTasksFailsClosedWhenWorkspaceAuthorityReadFails() throws Exception {
        doThrow(new IllegalStateException("authority unavailable")).when(authApi).findWorkspacesForUser(any());
        mvc.perform(get("/api/v1/tasks/me").header("Authorization", bearer()))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("DISCOVERY_UNAVAILABLE"));
    }

    @Test
    void myTasksReturnsAnEmptyPageForAnEmptyMembershipSetWithoutPartialData() throws Exception {
        doReturn(List.of()).when(authApi).findWorkspacesForUser(any());
        mvc.perform(get("/api/v1/tasks/me").header("Authorization", bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.totalElements").value(0))
                .andExpect(jsonPath("$.totalPages").value(0));
    }

    @Test
    void myTasksRejectsAWorkspaceOutsideTheCurrentMembershipSet() throws Exception {
        UUID allowed = UUID.randomUUID();
        doReturn(List.of(
                new WorkspaceSummary(allowed, "Allowed", "allowed", "MEMBER", Instant.parse("2026-12-10T00:00:00Z"))))
                .when(authApi).findWorkspacesForUser(any());
        mvc.perform(get("/api/v1/tasks/me").header("Authorization", bearer())
                        .param("workspaceId", UUID.randomUUID().toString()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
    }

    private String bearer() {
        return "Bearer " + tokens.generateAccessToken(member, member + "@devflow.test");
    }
}
