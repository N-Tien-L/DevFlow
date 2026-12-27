package io.devflow.split.gitci;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class SplitGitHubWebhookBodyLimitTest {

    @Test
    void rejectsOversizedChunkedBodiesBeforeTheEndOfTheRequest() throws Exception {
        try (var server = server(); var socket = new Socket("127.0.0.1", server.port())) {
            socket.setSoTimeout(3000);
            byte[] chunk = "x".repeat(65_537).getBytes(StandardCharsets.US_ASCII);
            var output = socket.getOutputStream();
            output.write(("POST /api/v1/gitci/webhook/github HTTP/1.1\r\n"
                    + "Host: 127.0.0.1\r\nContent-Type: application/json\r\nTransfer-Encoding: chunked\r\n\r\n"
                    + Integer.toHexString(chunk.length) + "\r\n").getBytes(StandardCharsets.US_ASCII));
            output.write(chunk);
            output.write("\r\n".getBytes(StandardCharsets.US_ASCII));
            output.flush();

            var response = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
            assertTrue(response.readLine().startsWith("HTTP/1.1 413 "));
        }
    }

    @Test
    void passesBodiesExactlyAtTheLimitToVerification() throws Exception {
        try (var server = server(); HttpClient client = HttpClient.newHttpClient()) {
            var request = HttpRequest.newBuilder(URI.create(server.webhookUrl(null)))
                    .timeout(Duration.ofSeconds(3))
                    .header("Content-Type", "application/json")
                    .header("X-GitHub-Delivery", "delivery-1")
                    .header("X-GitHub-Event", "ping")
                    .POST(HttpRequest.BodyPublishers.ofString("x".repeat(65_536)))
                    .build();

            assertEquals(401, client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode());
        }
    }

    private static SplitGitHubWebhookHttpServer server() throws Exception {
        var verifier = new GitHubRawWebhookVerifier(null, new byte[32]);
        var service = new SplitGitHubWebhookService(null, verifier, null);
        return new SplitGitHubWebhookHttpServer(service, Clock.systemUTC());
    }
}
