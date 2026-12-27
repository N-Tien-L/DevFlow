package io.devflow.split.gitci;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class GitHubRawWebhookVerifierTest {

    private static final UUID REPOSITORY_ID = UUID.randomUUID();
    private static final String SECRET = "test-binding-credential";
    private static final byte[] ENCRYPTION_KEY = new byte[32];

    @ParameterizedTest
    @ValueSource(strings = {"application/jsonp", "application/json+custom", "application/json; charset=iso-8859-1",
            "application/json; charset=unknown", "application/json, text/plain"})
    void rejectsUnsupportedMediaTypes(String contentType) throws Exception {
        var result = verify(contentType, "42", "42");

        assertFalse(result.ok());
        assertEquals(415, result.httpStatus());
        assertEquals("WEBHOOK_UNSUPPORTED_MEDIA", result.problemCode());
    }

    @ParameterizedTest
    @ValueSource(strings = {"application/json", "APPLICATION/JSON; charset=\"utf-8\""})
    void acceptsJsonWithOptionalUtf8Charset(String contentType) throws Exception {
        assertTrue(verify(contentType, "42", "42").ok());
    }

    @ParameterizedTest
    @ValueSource(strings = {"18446744073709551658", "-18446744073709551574", "\"42\"", "42.0"})
    void rejectsRepositoryIdsThatCannotBeComparedAsExactLongs(String payloadId) throws Exception {
        assertFalse(verify("application/json", payloadId, "42").ok());
    }

    @ParameterizedTest
    @ValueSource(strings = {"-42", "0"})
    void rejectsNonPositiveRepositoryIdsEvenWhenTheyMatchTheBinding(String id) throws Exception {
        assertFalse(verify("application/json", id, id).ok());
    }

    @ParameterizedTest
    @ValueSource(strings = {"1", "9223372036854775807"})
    void acceptsPositiveRepositoryIdsInTheLongRange(String id) throws Exception {
        assertTrue(verify("application/json", id, id).ok());
    }

    private static GitHubRawWebhookVerifier.VerificationResult verify(
            String contentType, String payloadId, String storedId) throws Exception {
        DataSource dataSource = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        PreparedStatement query = mock(PreparedStatement.class);
        ResultSet row = mock(ResultSet.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.prepareStatement(org.mockito.ArgumentMatchers.anyString())).thenReturn(query);
        when(query.executeQuery()).thenReturn(row);
        when(row.next()).thenReturn(true);
        when(row.getObject(1, UUID.class)).thenReturn(REPOSITORY_ID);
        when(row.getObject(2, UUID.class)).thenReturn(UUID.randomUUID());
        when(row.getObject(3, UUID.class)).thenReturn(UUID.randomUUID());
        when(row.getString(4)).thenReturn(storedId);
        when(row.getString(5)).thenReturn("devflow/example");
        when(row.getString(6)).thenReturn(
                GitCiOfflineBindingCommand.encryptCanonicalEnvelope(REPOSITORY_ID, SECRET, ENCRYPTION_KEY));
        when(row.getTimestamp(9)).thenReturn(Timestamp.from(Instant.EPOCH));

        byte[] body = ("{\"repository\":{\"id\":" + payloadId + "}}").getBytes(StandardCharsets.UTF_8);
        return new GitHubRawWebhookVerifier(dataSource, ENCRYPTION_KEY).verify(
                REPOSITORY_ID, "ping", "delivery-1", GitHubRawWebhookVerifier.signHmacSha256(body, SECRET),
                contentType, body, Instant.EPOCH);
    }
}
