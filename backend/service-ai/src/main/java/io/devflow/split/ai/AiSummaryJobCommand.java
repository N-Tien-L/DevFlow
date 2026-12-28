package io.devflow.split.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.split.contract.transport.ReplayAuthorization;
import io.devflow.split.transport.JdbcSplitTransportStore;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.SQLException;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;

/**
 * Offline decision about a CI summary whose provider result is unknown. {@code pay-again} permits one new attempt,
 * {@code give-up} publishes the text that says no summary is available. The running service does the rest.
 */
public final class AiSummaryJobCommand {
    private static final String USAGE = "usage: ci-summaries list | ci-summaries resolve --attempt KEY"
            + " --decision pay-again|give-up --operator NAME --reason TEXT --token-file PATH";
    private static final Set<String> OPTIONS =
            Set.of("--attempt", "--decision", "--operator", "--reason", "--token-file");

    private AiSummaryJobCommand() {
    }

    /** Returns 0 when done, 2 for a wrong command line and 3 when refused. */
    public static int run(DataSource data, Path provisionedTokenFile, String[] args) throws SQLException, IOException {
        var jobs = new AiCiSummaryJobStore(data, new JdbcSplitTransportStore(data, null), new ObjectMapper());
        if (args.length == 2 && "list".equals(args[1])) {
            var uncertain = jobs.uncertainJobs();
            uncertain.forEach(job -> System.out.println("CI_SUMMARY attempt=" + job.attemptKey()
                    + " pipeline=" + job.signal().pipelineId() + " workspace=" + job.signal().workspaceId()
                    + " repo=" + job.signal().repo() + " run=" + job.signal().providerRunId()
                    + "/" + job.signal().runAttempt()));
            System.out.println("CI_SUMMARY uncertain=" + uncertain.size());
            return 0;
        }
        Map<String, String> options = new HashMap<>();
        for (int i = 2; i + 1 < args.length; i += 2) {
            options.put(args[i], args[i + 1]);
        }
        String decision = options.get("--decision");
        if (args.length != 12 || !"resolve".equals(args[1]) || !options.keySet().equals(OPTIONS)
                || !Set.of("pay-again", "give-up").contains(decision)) {
            System.out.println(USAGE);
            return 2;
        }
        UUID attempt = UUID.fromString(options.get("--attempt"));
        String presented = Files.readString(Path.of(options.get("--token-file"))).strip();
        var auth = new ReplayAuthorization(options.get("--operator"), presented, options.get("--reason"),
                UUID.randomUUID(), Instant.now());
        boolean allowed = provisionedTokenFile != null && auth.isComplete() && MessageDigest.isEqual(
                Files.readString(provisionedTokenFile).strip().getBytes(StandardCharsets.UTF_8),
                presented.getBytes(StandardCharsets.UTF_8));
        String outcome = !allowed ? "DENIED_403" : "pay-again".equals(decision) ? "PAY_AGAIN" : "GAVE_UP";
        boolean found = jobs.resolve(attempt, "CI_SUMMARY_" + outcome, auth);
        System.out.println("CI_SUMMARY attempt=" + attempt + " outcome=" + (found ? outcome : "NOT_UNCERTAIN"));
        return allowed && found ? 0 : 3;
    }
}
