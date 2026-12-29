package io.devflow.gitci.internal;

import io.devflow.gitci.api.TaskPullRequestDetailsResponse;
import io.devflow.gitci.api.TaskPullRequestListResponse;
import io.devflow.gitci.api.TaskPullRequestListResponse.PullRequest;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
class TaskPullRequestService {
    static final int LAST_PAGE = 49;
    private static final int PAGE_SIZE = 20;

    private static final String SCOPED_LINKS = """
            FROM git_pull_request_task_links link
            JOIN pull_requests pr ON pr.id = link.pull_request_id
            JOIN repositories repo ON repo.id = pr.repository_id
            WHERE repo.workspace_id = ? AND link.task_id = ? AND repo.provider = 'GITHUB'
            """;
    private static final String ACTIVITY_ORDER = """
            ORDER BY CASE pr.status WHEN 'OPEN' THEN 1 WHEN 'MERGED' THEN 2 WHEN 'CLOSED' THEN 3 ELSE 4 END,
                     COALESCE(pr.provider_updated_at, pr.updated_at) DESC, pr.pr_number DESC, pr.id DESC
            """;

    private final GitCiReadService access;
    private final JdbcTemplate jdbc;
    private final GitHubPullRequestReader provider;
    private final ObjectProvider<GitCiRestConfiguration.RequestDeadline> deadline;

    TaskPullRequestService(GitCiReadService access, JdbcTemplate jdbc, GitHubPullRequestReader provider,
                           ObjectProvider<GitCiRestConfiguration.RequestDeadline> deadline) {
        this.access = access;
        this.jdbc = jdbc;
        this.provider = provider;
        this.deadline = deadline;
    }

    TaskPullRequestListResponse list(UUID workspaceId, UUID taskId, int page) {
        return access.readForTask("task_pull_requests", workspaceId, taskId, () -> {
            List<PullRequest> rows = access.inReadOnlyTx(() -> {
                jdbc.execute("SET LOCAL statement_timeout = '3s'");
                return jdbc.query("""
                        SELECT pr.id, pr.pr_number, pr.title, pr.status, repo.name, repo.repository_url
                        """ + SCOPED_LINKS + ACTIVITY_ORDER + " LIMIT ? OFFSET ?", (rs, index) -> new PullRequest(
                        rs.getObject("id", UUID.class), rs.getInt("pr_number"),
                        GitHubUrlBuilder.sanitizeInlineText(rs.getString("title"), 255), rs.getString("status"),
                        GitHubUrlBuilder.sanitizeInlineText(rs.getString("name"), 255),
                        GitHubUrlBuilder.pullRequestUrl(rs.getString("repository_url"), rs.getInt("pr_number"))),
                        workspaceId, taskId, page < LAST_PAGE ? PAGE_SIZE + 1 : PAGE_SIZE, page * PAGE_SIZE);
            });
            boolean more = rows.size() > PAGE_SIZE;
            return new TaskPullRequestListResponse(workspaceId, taskId, page, more,
                    more ? rows.subList(0, PAGE_SIZE) : rows);
        });
    }

    TaskPullRequestDetailsResponse details(UUID workspaceId, UUID taskId, UUID prId) {
        return access.readForTask("task_pull_request_checks", workspaceId, taskId, () -> {
            RepositoryPullRequest target = access.inReadOnlyTx(() -> {
                jdbc.execute("SET LOCAL statement_timeout = '3s'");
                // Hiding the GitHub id of a disconnected repository makes the reader answer NOT_CONFIGURED
                // without calling GitHub; the links DevFlow already stored stay readable.
                return jdbc.query("""
                        SELECT pr.pr_number, repo.id, repo.repository_url,
                               CASE WHEN repo.disconnected_at IS NULL THEN repo.remote_repo_id END AS remote_repo_id
                        """ + SCOPED_LINKS + " AND pr.id = ?", (rs, index) -> new RepositoryPullRequest(
                        rs.getObject("id", UUID.class), rs.getString("remote_repo_id"),
                        rs.getString("repository_url"), rs.getInt("pr_number")), workspaceId, taskId, prId)
                        .stream().findFirst().orElseThrow(GitCiReadException::pullRequestNotFound);
            });
            var request = deadline.getIfAvailable();
            return provider.read(workspaceId, taskId, prId, target, new GitHubPullRequestReader.CallLimit(
                    request == null ? Instant.MAX : request.expiresAt(), () -> connected(target)));
        });
    }

    private boolean connected(RepositoryPullRequest target) {
        try {
            return Boolean.TRUE.equals(jdbc.queryForObject("""
                    SELECT EXISTS (SELECT 1 FROM repositories
                                   WHERE id = ? AND remote_repo_id = ? AND disconnected_at IS NULL)
                    """, Boolean.class, target.repositoryId(), target.remoteRepositoryId()));
        } catch (DataAccessException unknown) {
            return false;
        }
    }

    record RepositoryPullRequest(UUID repositoryId, String remoteRepositoryId,
                                 String repositoryUrl, int prNumber) {}
}
