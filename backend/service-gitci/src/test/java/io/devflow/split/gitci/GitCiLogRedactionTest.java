package io.devflow.split.gitci;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class GitCiLogRedactionTest {

    @Test
    void redactsCredentialAssignmentsAndEmailAddressesFromExcerpts() {
        String excerpt = GitCiLogFetchAndOutboxWorker.sanitizeAndBound("""
                DB_PASSWORD='database credential canary'
                API_KEY=plain-api-credential
                job owner: build-user@example.test
                ##[error] compilation failed
                """);

        assertFalse(excerpt.contains("database credential canary"));
        assertFalse(excerpt.contains("plain-api-credential"));
        assertFalse(excerpt.contains("build-user@example.test"));
        assertTrue(excerpt.contains("compilation failed"));
    }
}
