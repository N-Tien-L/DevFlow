package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.devflow.auth.api.AuthApi;
import io.devflow.auth.api.WorkspaceSummary;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.BoardSummary;
import io.devflow.common.security.AuthenticatedActor;
import io.devflow.gitci.api.RegisterGitHubRepositoryRequest;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;

/** Fast unit coverage for the fail-closed and authorization branches of onboarding. */
class GitHubRepositoryOnboardingServiceTest {
    private static final UUID USER = UUID.fromString("c0580000-0000-4000-8000-000000000010");
    private static final UUID WORKSPACE = UUID.fromString("c0580000-0000-4000-8000-000000000011");
    private static final UUID BOARD = UUID.fromString("c0580000-0000-4000-8000-000000000012");
    private static final UUID FOREIGN_BOARD = UUID.fromString("c0580000-0000-4000-8000-000000000013");

    private AuthApi authApi;
    private BoardApi boardApi;
    private RepositorySecretProperties secretProperties;
    private RepositoryOnboardingProperties onboardingProperties;

    @BeforeEach
    void setUp() {
        authApi = mock(AuthApi.class);
        boardApi = mock(BoardApi.class);
        secretProperties = new RepositorySecretProperties();
        onboardingProperties = new RepositoryOnboardingProperties();
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new TestActor(), null, List.of()));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void surfacesUnavailableAuthLookupsWithoutWriting() {
        when(authApi.findWorkspacesForUser(USER)).thenThrow(new IllegalStateException("auth down"));
        GitHubRepositoryOnboardingService authDown = new GitHubRepositoryOnboardingService(
                mock(JdbcTemplate.class), mock(PlatformTransactionManager.class), authApi, boardApi,
                new GitCiReadRateLimiter(100, 60), new RepositorySecretCipher(secretProperties),
                onboardingProperties, new SimpleMeterRegistry());
        assertThatThrownBy(() -> authDown.list(WORKSPACE))
                .isInstanceOfSatisfying(GitCiReadException.class,
                        ex -> assertThat(ex.status()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
    }

    @Test
    void surfacesUnavailableBoardLookupsWithoutWriting() {
        when(authApi.findWorkspacesForUser(USER)).thenReturn(List.of(
                new WorkspaceSummary(WORKSPACE, "Workspace", "workspace", "OWNER", Instant.now())));
        when(boardApi.findBoard(BOARD)).thenThrow(new IllegalStateException("board down"));
        GitHubRepositoryOnboardingService boardDown = new GitHubRepositoryOnboardingService(
                mock(JdbcTemplate.class), mock(PlatformTransactionManager.class), authApi, boardApi,
                new GitCiReadRateLimiter(100, 60), new RepositorySecretCipher(secretProperties),
                onboardingProperties, new SimpleMeterRegistry());
        assertThatThrownBy(() -> boardDown.register(WORKSPACE, request("devflow/app", BOARD)))
                .isInstanceOfSatisfying(GitCiReadException.class,
                        ex -> assertThat(ex.status()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
    }

    @Test
    void rateLimitsManagerReadsPerUser() {
        when(authApi.findWorkspacesForUser(USER)).thenReturn(List.of(
                new WorkspaceSummary(WORKSPACE, "Workspace", "workspace", "OWNER", Instant.now())));
        GitHubRepositoryOnboardingService service = new GitHubRepositoryOnboardingService(
                mock(JdbcTemplate.class), mock(PlatformTransactionManager.class), authApi, boardApi,
                new GitCiReadRateLimiter(1, 60), new RepositorySecretCipher(secretProperties),
                onboardingProperties, new SimpleMeterRegistry());
        service.list(WORKSPACE);
        assertThatThrownBy(() -> service.list(WORKSPACE))
                .isInstanceOfSatisfying(GitCiReadException.class,
                        ex -> assertThat(ex.status()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS));
    }

    private GitHubRepositoryOnboardingService service(String role) {
        when(authApi.findWorkspacesForUser(USER)).thenReturn(List.of(
                new WorkspaceSummary(WORKSPACE, "Workspace", "workspace", role, Instant.now())));
        when(boardApi.findBoard(BOARD)).thenReturn(Optional.of(
                new BoardSummary(BOARD, WORKSPACE, "Board", null, false, Instant.now(), Instant.now())));
        when(boardApi.findBoard(FOREIGN_BOARD)).thenReturn(Optional.of(
                new BoardSummary(FOREIGN_BOARD, UUID.randomUUID(), "Foreign", null, false,
                        Instant.now(), Instant.now())));
        return new GitHubRepositoryOnboardingService(
                mock(JdbcTemplate.class),
                mock(PlatformTransactionManager.class),
                authApi,
                boardApi,
                new GitCiReadRateLimiter(100, 60),
                new RepositorySecretCipher(secretProperties),
                onboardingProperties,
                new SimpleMeterRegistry());
    }

    private static RegisterGitHubRepositoryRequest request(String repository, UUID boardId) {
        return new RegisterGitHubRepositoryRequest(repository, boardId);
    }

    @Test
    void rejectsMembersAndForeignWorkspaces() {
        GitHubRepositoryOnboardingService member = service("MEMBER");
        assertThatThrownBy(() -> member.list(WORKSPACE))
                .isInstanceOfSatisfying(GitCiReadException.class,
                        ex -> assertThat(ex.status()).isEqualTo(HttpStatus.FORBIDDEN));

        GitHubRepositoryOnboardingService other = service("MEMBER");
        assertThatThrownBy(() -> other.list(UUID.randomUUID()))
                .isInstanceOfSatisfying(GitCiReadException.class,
                        ex -> assertThat(ex.code()).isEqualTo("WORKSPACE_NOT_FOUND"));
    }

    @Test
    void rejectsBoardsFromAnotherWorkspace() {
        GitHubRepositoryOnboardingService service = service("OWNER");
        assertThatThrownBy(() -> service.register(WORKSPACE, request("devflow/app", FOREIGN_BOARD)))
                .isInstanceOfSatisfying(GitCiReadException.class,
                        ex -> assertThat(ex.code()).isEqualTo("BOARD_NOT_IN_WORKSPACE"));
    }

    @Test
    void failsClosedWhenCallbackUrlOrEncryptionKeyIsUnavailable() {
        onboardingProperties.setPublicBaseUrl(null);
        GitHubRepositoryOnboardingService noBaseUrl = service("OWNER");
        assertThatThrownBy(() -> noBaseUrl.register(WORKSPACE, request("devflow/app", BOARD)))
                .isInstanceOfSatisfying(GitCiReadException.class,
                        ex -> assertThat(ex.code()).isEqualTo("CALLBACK_URL_UNAVAILABLE"));

        onboardingProperties.setPublicBaseUrl("https://devflow.example.com");
        GitHubRepositoryOnboardingService noKey = service("OWNER");
        assertThatThrownBy(() -> noKey.register(WORKSPACE, request("devflow/app", BOARD)))
                .isInstanceOfSatisfying(GitCiReadException.class,
                        ex -> assertThat(ex.code()).isEqualTo("SECRET_STORAGE_UNAVAILABLE"));
        assertThatThrownBy(() -> noKey.rotate(WORKSPACE, BOARD))
                .isInstanceOfSatisfying(GitCiReadException.class,
                        ex -> assertThat(ex.code()).isEqualTo("SECRET_STORAGE_UNAVAILABLE"));
    }

    @Test
    void rejectsUrlSyntaxAndMalformedNamesBeforeAnyWrite() {
        GitHubRepositoryOnboardingService service = service("OWNER");
        for (String value : List.of("https://github.com/devflow/app", "devflow", "devflow/app/extra",
                "devflow//app", " devflow/app", "devflow/app?x=1", "-bad/app", "devflow/..")) {
            assertThatThrownBy(() -> service.register(WORKSPACE, request(value, BOARD)))
                    .as("repository %s", value)
                    .isInstanceOfSatisfying(GitCiReadException.class,
                            ex -> assertThat(ex.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        }
    }

    private static final class TestActor implements AuthenticatedActor {
        @Override
        public UUID userId() {
            return USER;
        }
    }
}