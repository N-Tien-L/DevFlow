package io.devflow.split.gitci;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;

/** Returns the sanitized excerpt only for the owning workspace and the exact failed attempt. */
public final class GitCiScopedExcerptReader {
    private final JdbcTemplate jdbc;

    public record Excerpt(String content, Instant expiresAt) {}

    public GitCiScopedExcerptReader(DataSource data) {
        jdbc = new JdbcTemplate(data);
        jdbc.setQueryTimeout(1);
    }

    public Optional<Excerpt> read(UUID workspace, UUID pipeline, UUID failure, Instant now) {
        return jdbc.query("""
                SELECT failure.raw_log_snippet, failure.log_expires_at
                FROM ci_failures failure
                JOIN ci_pipelines pipeline ON pipeline.id = failure.pipeline_id
                JOIN repositories repo ON repo.id = pipeline.repository_id
                WHERE repo.workspace_id = ? AND repo.disconnected_at IS NULL AND pipeline.id = ? AND failure.id = ?
                  AND pipeline.status = 'FAILED' AND failure.log_status = 'READY'
                  AND failure.log_expires_at > ? AND failure.log_bytes BETWEEN 1 AND 16384
                """, rows -> rows.next() ? Optional.of(new Excerpt(
                        rows.getString(1), rows.getTimestamp(2).toInstant())) : Optional.empty(),
                workspace, pipeline, failure, Timestamp.from(now));
    }
}
