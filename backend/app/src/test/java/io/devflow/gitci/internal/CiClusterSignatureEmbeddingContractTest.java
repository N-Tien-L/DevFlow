package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;

import io.devflow.ai.api.AiServiceApi;
import io.devflow.ai.api.EmbeddingInput;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Cross-module contract check verifying that {@link CiClusterSignature#extract(String)} outputs across all
 * supported languages and the {@code log <template>} fallback pass {@code CiEmbeddingClient.valid()} without
 * weakening package-private visibility or adding {@code impl -> impl} imports.
 */
@SpringBootTest(properties = {
        "devflow.ai.provider=gemini",
        "devflow.ai.embedding.provider=openai",
        "devflow.ai.embedding.api-key=fixture",
        "devflow.ai.embedding.timeout=2s"
})
class CiClusterSignatureEmbeddingContractTest {
    private static final AtomicInteger CONNECTIONS = new AtomicInteger();
    private static ServerSocket server;
    private static volatile boolean running;
    private static Thread acceptor;

    private static int startClosingTlsStub() {
        try {
            server = new ServerSocket(0, 16, InetAddress.getByAddress(new byte[] {127, 0, 0, 1}));
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        running = true;
        acceptor = Thread.ofPlatform().daemon().name("embed-contract-stub").start(() -> {
            while (running) {
                try (var socket = server.accept()) {
                    CONNECTIONS.incrementAndGet();
                    // Close immediately after counting so the TLS handshake fails fast without blocking.
                } catch (IOException ignored) {
                    if (!running) break;
                }
            }
        });
        return server.getLocalPort();
    }

    @AfterAll
    static void stopStub() throws IOException {
        running = false;
        if (server != null) server.close();
        if (acceptor != null) acceptor.interrupt();
    }

    @DynamicPropertySource
    static void embeddingProps(DynamicPropertyRegistry registry) {
        int port = startClosingTlsStub();
        registry.add("devflow.ai.embedding.base-url", () -> "https://127.0.0.1:" + port);
    }

    @Autowired
    private AiServiceApi ai;

    @Test
    void extractedSignaturesAcrossAllLanguagesReachEmbeddingClientWhileUnsafeInputsAreRejected() {
        CONNECTIONS.set(0);

        List<String> samples = List.of(
                """
                org.springframework.web.util.NestedServletException: boom
                Caused by: java.lang.IllegalStateException: user alice@example.com failed on 10.0.0.1:5432
                    at io.devflow.board.TaskService.<init>(TaskService.java:18)
                """,
                """
                Traceback (most recent call last):
                  File "/workspace/src/orders.py", line 42, in create_order
                    raise KeyError(user_id)
                  File "C:\\repo\\src\\main.py", line 10, in <module>
                    create_order()
                KeyError: missing
                """,
                """
                TypeError: Cannot read properties of undefined
                    at async handleOrder (/app/src/handler.ts:19:11)
                    at /app/src/server.js:88:5
                """,
                """
                runtime.TypeAssertionError: interface conversion
                github.com/devflow/svc/internal/api.(*Server).Handle(0xc00012a000, {0x0, 0x0})
                """,
                """
                CustomError: index out of bounds
                   0: 0x55a1b2c3 - my_crate::engine::eval
                """,
                "2026-12-14 10:00:00 WARN retrying connection to postgresql://app:a@secret,part@10.0.0.1:5432/prod"
        );

        UUID workspace = UUID.randomUUID();
        for (String raw : samples) {
            CiClusterSignature signature = CiClusterSignature.extract(raw);
            assertThat(signature).isNotNull();
            assertThat(signature.exportSignature()).isNotNull();
            int before = CONNECTIONS.get();
            ai.embed(new EmbeddingInput(workspace, signature.exportSignature()));
            assertThat(CONNECTIONS.get())
                    .as("expected CiEmbeddingClient.valid() to accept extracted signature and open a connection: %s",
                            signature.exportSignature())
                    .isGreaterThan(before);
        }

        int afterValid = CONNECTIONS.get();
        for (String unsafe : List.of("error user@example.com", "error ValueError: github_pat_1234567890abcdef")) {
            ai.embed(new EmbeddingInput(workspace, unsafe));
            assertThat(CONNECTIONS.get())
                    .as("expected CiEmbeddingClient.valid() to reject unsafe input with zero connections: %s", unsafe)
                    .isEqualTo(afterValid);
        }
    }
}
