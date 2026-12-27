package io.devflow.notification.internal;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import org.apache.hc.client5.http.DnsResolver;
import org.springframework.context.ApplicationContext;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * A local TLS server that stands in for Slack, Discord and Teams. A connected service keeps its own address check,
 * host list, limits and timeouts. Only the answer of the name server is made up, and a connection to an address that
 * passed the check ends here.
 */
public final class ChatReceiver implements AutoCloseable {
    public static final String PUBLIC_ADDRESS = "93.184.216.34";

    public record Post(String host, String path, String body) {}

    private final HttpsServer server;
    private final SSLContext trust;
    private final List<Post> posts = new CopyOnWriteArrayList<>();
    /** Path to the status it answers with. */
    private final Map<String, Integer> statuses = new ConcurrentHashMap<>();
    /** Path to the latch that its answer waits for. */
    private final Map<String, CountDownLatch> held = new ConcurrentHashMap<>();
    private volatile Supplier<String> dns = () -> PUBLIC_ADDRESS;
    private volatile Runnable onPost = () -> { };

    public ChatReceiver(Path directory) throws Exception {
        Path file = directory.resolve("receiver.p12");
        var keytool = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                "-genkeypair", "-alias", "receiver", "-keyalg", "EC", "-validity", "2", "-dname", "CN=receiver",
                "-ext", "SAN=dns:hooks.slack.com,dns:discord.com,dns:acme.webhook.office.com",
                "-storetype", "PKCS12", "-keystore", file.toString(), "-storepass", "changeit")
                .redirectErrorStream(true).start();
        keytool.getInputStream().readAllBytes();
        if (!keytool.waitFor(60, TimeUnit.SECONDS) || keytool.exitValue() != 0) {
            throw new IllegalStateException("No certificate for the receiver");
        }
        var store = KeyStore.getInstance("PKCS12");
        try (var input = Files.newInputStream(file)) {
            store.load(input, "changeit".toCharArray());
        }
        var keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(store, "changeit".toCharArray());
        var identity = SSLContext.getInstance("TLS");
        identity.init(keys.getKeyManagers(), null, null);
        var trusted = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trusted.init(store);
        trust = SSLContext.getInstance("TLS");
        trust.init(null, trusted.getTrustManagers(), null);
        server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 32);
        server.setHttpsConfigurator(new HttpsConfigurator(identity));
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", exchange -> {
            try (exchange) {
                String path = exchange.getRequestURI().getRawPath();
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                onPost.run();
                posts.add(new Post(exchange.getRequestHeaders().getFirst("Host"), path, body));
                var latch = held.get(path);
                if (latch != null) latch.await(20, TimeUnit.SECONDS);
                int status = statuses.getOrDefault(path, 200);
                if (status / 100 == 3) exchange.getResponseHeaders().set("Location", "https://discord.com/elsewhere");
                byte[] answer = "ok".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(status, answer.length);
                exchange.getResponseBody().write(answer);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
    }

    /** Makes the service look names up here and reach this server at every address that passes its check. */
    public void connect(ApplicationContext service) {
        var resolver = service.getBean(ChatWebhookDnsResolver.class);
        ChatWebhookDnsResolver.Lookup lookup = host -> new InetAddress[] {InetAddress.getByName(dns.get())};
        ReflectionTestUtils.setField(resolver, "lookup", lookup);
        var checked = new DnsResolver() {
            @Override
            public InetAddress[] resolve(String host) throws UnknownHostException {
                resolver.resolve(host);
                return new InetAddress[] {InetAddress.getByName("127.0.0.1")};
            }

            @Override
            public String resolveCanonicalHostname(String host) {
                return host;
            }
        };
        var client = service.getBean(ChatWebhookHttpClient.class);
        var local = new ChatWebhookHttpClient(service.getBean(ChatWebhookUrlValidator.class), checked,
                host -> server.getAddress().getPort(), trust,
                (boolean) ReflectionTestUtils.getField(client, "reusesConnections"));
        ReflectionTestUtils.setField(client, "client", ReflectionTestUtils.getField(local, "client"));
    }

    public List<Post> posts() {
        return List.copyOf(posts);
    }

    public List<Post> posts(String path) {
        return posts.stream().filter(post -> post.path().equals(path)).toList();
    }

    public void answer(String path, int status) {
        statuses.put(path, status);
    }

    public CountDownLatch hold(String path) {
        var latch = new CountDownLatch(1);
        held.put(path, latch);
        return latch;
    }

    public void lookup(Supplier<String> answer) {
        dns = answer;
    }

    public void onPost(Runnable check) {
        onPost = check;
    }

    public void reset() {
        held.values().forEach(CountDownLatch::countDown);
        held.clear();
        statuses.clear();
        posts.clear();
        dns = () -> PUBLIC_ADDRESS;
        onPost = () -> { };
    }

    @Override
    public void close() throws IOException {
        reset();
        server.stop(0);
    }
}
