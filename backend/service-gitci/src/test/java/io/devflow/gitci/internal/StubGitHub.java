package io.devflow.gitci.internal;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.function.Predicate;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

/** GitHub and its log storage on loopback with TLS. The client believes that it talks to the real host names. */
public final class StubGitHub implements AutoCloseable {
    public static final String STORAGE = "results-receiver.actions.githubusercontent.com";
    public static final String SHA = "d".repeat(40);

    public record Request(String host, String path, String authorization) { }

    @FunctionalInterface
    public interface Reply {
        void send(HttpExchange exchange) throws IOException;
    }

    public final List<Request> requests = new CopyOnWriteArrayList<>();
    public final List<String> lookups = new CopyOnWriteArrayList<>();
    private final Map<String, Reply> replies = new ConcurrentHashMap<>();
    private final HttpsServer server;
    private final SSLContext tls;
    private volatile Runnable beforeEach = () -> { };

    public StubGitHub(Path directory) throws Exception {
        Path store = directory.resolve("stub-" + UUID.randomUUID() + ".p12");
        var keytool = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                "-genkeypair", "-alias", "stub", "-keyalg", "EC", "-dname", "CN=stub", "-validity", "2",
                "-ext", "SAN=dns:api.github.com,dns:" + STORAGE, "-storetype", "PKCS12", "-storepass", "stub-only",
                "-keystore", store.toString()).redirectErrorStream(true).start();
        keytool.getInputStream().readAllBytes();
        if (keytool.waitFor() != 0) throw new IllegalStateException("keytool failed");
        var keys = KeyStore.getInstance("PKCS12");
        try (var input = Files.newInputStream(store)) {
            keys.load(input, "stub-only".toCharArray());
        }
        var identity = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        identity.init(keys, "stub-only".toCharArray());
        var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        var trusted = KeyStore.getInstance("PKCS12");
        trusted.load(null, null);
        trusted.setCertificateEntry("stub", keys.getCertificate("stub"));
        trust.init(trusted);
        tls = SSLContext.getInstance("TLS");
        tls.init(identity.getKeyManagers(), trust.getTrustManagers(), null);
        server = HttpsServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 16);
        server.setHttpsConfigurator(new HttpsConfigurator(tls));
        server.setExecutor(Executors.newCachedThreadPool(task -> {
            var thread = new Thread(task, "stub-github");
            thread.setDaemon(true);
            return thread;
        }));
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().toString();
            requests.add(new Request(exchange.getRequestHeaders().getFirst("Host"), path,
                    exchange.getRequestHeaders().getFirst("Authorization")));
            try (exchange) {
                beforeEach.run();
                replies.getOrDefault(path, status(404)).send(exchange);
            }
        });
        server.start();
    }

    public GitHubActionsLogs logs(Path credentials) throws IOException {
        return logs(GitHubActionsLogs.properties(credentials), address -> true);
    }

    GitHubActionsLogs logs(GitHubActionsProperties properties, Predicate<InetAddress> allowed) {
        return new GitHubActionsLogs(properties, new GitHubActionsReadClient(properties, host -> {
            lookups.add(host);
            return new InetAddress[] {InetAddress.getLoopbackAddress()};
        }, allowed, tls, server.getAddress().getPort()));
    }

    /** Runs before each answer, while the client waits. */
    public void beforeEach(Runnable work) { beforeEach = work; }

    public void on(String path, Reply reply) { replies.put(path, reply); }

    /** One failed job whose log archive waits behind the usual redirect. */
    public void failedRun(String name, int remoteId, String run, Map<String, byte[]> archive) throws IOException {
        String path = "/repos/" + name + "/actions/runs/" + run + "/attempts/1";
        on(path, json("""
                {"id":%s,"run_attempt":1,"head_sha":"%s","status":"completed","conclusion":"failure","repository":{"id":%d}}
                """.formatted(run, SHA, remoteId)));
        on(path + "/jobs?per_page=100&page=1", json("""
                {"total_count":1,"jobs":[{"id":5,"run_id":%s,"run_attempt":1,"head_sha":"%s","name":"build",
                 "conclusion":"failure","steps":[{"name":"Test","conclusion":"failure"}]}]}
                """.formatted(run, SHA)));
        on(path + "/logs", redirect("https://" + STORAGE + "/archive/" + run + "?sig=signed-canary"));
        on("/archive/" + run + "?sig=signed-canary", bytes(zip(archive)));
    }

    public static Map<String, byte[]> log(String text) {
        return Map.of("build/1_Test.txt", text.getBytes(StandardCharsets.UTF_8));
    }

    static byte[] zip(Map<String, byte[]> entries) throws IOException {
        var output = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(output)) {
            for (var entry : new LinkedHashMap<>(entries).entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        return output.toByteArray();
    }

    static Reply status(int code) { return exchange -> exchange.sendResponseHeaders(code, -1); }

    static Reply redirect(String location) {
        return exchange -> {
            exchange.getResponseHeaders().set("Location", location);
            exchange.sendResponseHeaders(302, -1);
        };
    }

    static Reply json(String body) { return bytes(body.getBytes(StandardCharsets.UTF_8)); }

    static Reply bytes(byte[] body) {
        return exchange -> {
            exchange.sendResponseHeaders(200, 0);
            exchange.getResponseBody().write(body);
        };
    }

    @Override
    public void close() { server.stop(0); }
}
