package io.devflow.split;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Pattern;
import static io.devflow.split.SplitRuntimeEndpoints.hmac;

/** Private owner reads. Sign the complete path, caller, target and response. */
final class ScopedReads {
    private static final Pattern UUID_PATH = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final Pattern TASK_KEYS = Pattern.compile("T-[0-9]{3,4}(,T-[0-9]{3,4}){0,99}");
    /** A pipeline id is the caller's free text, so it travels as URL-safe base64. */
    private static final Pattern ENCODED_PIPELINE_ID = Pattern.compile("[A-Za-z0-9_-]{1,1360}");
    private static final Pattern EPOCH_MILLIS = Pattern.compile("[0-9]{13}");
    /** The largest page of the deadline-risk scan, which reads one row more than it evaluates. */
    static final int MAX_DUE_TASKS = 1_001;
    /** Microseconds since 1970, the resolution of the stored timestamps. */
    private static final Pattern EPOCH_MICROS = Pattern.compile("[0-9]{1,16}");
    private static final Pattern AUDIT_ACTION = Pattern.compile("[A-Z][A-Z_]{0,39}");
    /** The largest page of audit rows, which {@code WorkspaceAuditSliceQuery} also enforces. */
    static final int MAX_AUDIT_ROWS = 500;
    /** Stands for a filter that is not set. */
    static final String NO_FILTER = "-";
    private static final String UUID_ARGUMENT = UUID_PATH.pattern();
    private static final Pattern UUID_LIST = Pattern.compile(
            UUID_ARGUMENT + "(," + UUID_ARGUMENT + "){0,99}");

    private final byte[] key;
    private final String caller;
    private final Function<String, String> readOrigin;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(300)).build();

    ScopedReads(String caller) {
        this(caller, SplitRuntimeEndpoints.loadInternalHmacKey(), owner -> "http://" + owner + ":8083");
    }

    ScopedReads(String caller, byte[] key, Function<String, String> readOrigin) {
        this.caller = caller;
        this.key = Objects.requireNonNull(key);
        this.readOrigin = readOrigin;
    }

    String get(String owner, String resource) {
        return get(owner, resource, Duration.ofSeconds(2));
    }

    String get(String owner, String resource, Duration timeout) {
        if (timeout.isNegative() || timeout.isZero()) {
            throw new IllegalStateException("Owner read budget expired");
        }
        String path = "/reads/" + caller + "/" + Instant.now().getEpochSecond() + "/" + resource;
        String signature = hmac(key, owner + path);
        var request = HttpRequest.newBuilder(URI.create(readOrigin.apply(owner) + path))
                .timeout(timeout).header("X-Read", signature).build();
        // The request timeout ends with the headers, so the whole answer gets its own.
        var exchange = client.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        try {
            var response = exchange.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
            if (response.statusCode() == 200 && matches(hmac(key, signature + response.body()),
                    response.headers().firstValue("X-Result").orElse(""))) return response.body();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException ignored) {
            // A failed lookup must never become an empty decision.
        } finally {
            exchange.cancel(true);
        }
        throw new IllegalStateException("Owner read unavailable");
    }

    boolean member(UUID workspace, UUID user) {
        return "true".equals(get("auth", "member/" + workspace + "/" + user));
    }

    static boolean matches(String expected, String actual) {
        return actual != null && MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8));
    }

    private static boolean isAllowedRead(String owner, String caller, String read) {
        return switch (owner) {
            case "auth" -> switch (read) {
                case "member" -> "gitci".equals(caller) || "notification".equals(caller) || "board".equals(caller)
                        || "ai".equals(caller);
                // Whether an MCP token that Auth accepted before is still good. It names the token, never its secret.
                case "mcp-token" -> "gateway".equals(caller);
                // What a session asks Auth with its JWT. An MCP call has none, so it names its token instead.
                case "mcp-workspaces", "member-names" -> "ai".equals(caller);
                // One decision about up to 100 users, for the audience of an alert.
                case "members" -> "notification".equals(caller);
                // The address of an email alert, and which members still exist for the cleanup of their settings.
                case "email", "known-members" -> "notification".equals(caller);
                // Whether a workspace still exists, before a chat message or a new deadline flag about it.
                // Also before any service erases one.
                case "workspace" -> "notification".equals(caller) || "ai".equals(caller) || "board".equals(caller)
                        || "gitci".equals(caller);
                // Whether an account still exists, before its references are erased.
                case "user" -> "board".equals(caller) || "gitci".equals(caller) || "notification".equals(caller);
                // Notification needs it so that nobody is alerted about their own pull request.
                case "actor" -> "gitci".equals(caller) || "notification".equals(caller);
                default -> false;
            };
            case "gitci" -> "ai".equals(caller) && switch (read) {
                case "excerpt", "task-git", "project-git", "task-attempt", "linked-attempt", "failure-context",
                        "failure-evidence" -> true;
                default -> false;
            };
            case "board" -> switch (read) {
                case "board" -> "gitci".equals(caller) || "notification".equals(caller);
                // Whether a board can be the default of a workspace, and the Board rows of the combined audit log.
                // Auth checks that the caller administers the workspace before it asks for rows.
                case "default-board", "audit-slice" -> "auth".equals(caller);
                // Unlike "task", "task-visible" also confirms archived tasks. Ingestion must keep using "task".
                case "task", "task-visible", "refs", "task-columns" -> "gitci".equals(caller);
                case "assignees", "watchers", "comment-excerpt", "task-context", "task-contexts",
                        "active-task-contexts", "known-boards" -> "notification".equals(caller);
                // Task text and comments. "task-home" answers with identifiers only, so that the caller can be
                // checked for membership before anything else is read.
                case "task-titles", "task-home", "ai-task", "ai-thread", "ai-checklist", "ai-checklist-items",
                        "ai-tasks", "ai-facts" -> "ai".equals(caller);
                // Spans all workspaces, because the deadline-risk scan is not run for anybody. IDs, dates and states only.
                case "due-tasks" -> "ai".equals(caller);
                // The title in a chat message, and whether deadline alerts still fit their tasks.
                case "task-title", "task-deadline", "task-deadlines" -> "notification".equals(caller);
                default -> false;
            };
            default -> false;
        };
    }

    private static boolean validArguments(String[] path) {
        if ("actor".equals(path[4])) {
            if (path.length != 6 || !path[5].matches("[1-9][0-9]{0,18}")) return false;
            try {
                Long.parseLong(path[5]);
                return true;
            } catch (NumberFormatException invalid) {
                return false;
            }
        }
        if ("due-tasks".equals(path[4])) {
            return path.length == 8 && EPOCH_MILLIS.matcher(path[5]).matches() && EPOCH_MILLIS.matcher(path[6]).matches()
                    && path[5].compareTo(path[6]) <= 0 && path[7].matches("[1-9][0-9]{0,3}")
                    && Integer.parseInt(path[7]) <= MAX_DUE_TASKS;
        }
        if ("audit-slice".equals(path[4])) {
            return validAuditSlice(path);
        }
        if (Set.of("email", "workspace", "user", "task-titles", "ai-tasks", "ai-facts", "project-git", "task-home").contains(path[4])) {
            return path.length == 6 && UUID_PATH.matcher(path[5]).matches();
        }
        if ("linked-attempt".equals(path[4])) {
            return path.length == 8 && UUID_PATH.matcher(path[5]).matches() && UUID_PATH.matcher(path[6]).matches()
                    && ENCODED_PIPELINE_ID.matcher(path[7]).matches();
        }
        if ("member-names".equals(path[4])) {
            return path.length == 9 && UUID_PATH.matcher(path[5]).matches() && UUID_PATH.matcher(path[6]).matches()
                    && UUID_PATH.matcher(path[7]).matches() && UUID_LIST.matcher(path[8]).matches();
        }
        if (isUuidList(path[4])) {
            return path.length == 7 && UUID_PATH.matcher(path[5]).matches()
                    && UUID_LIST.matcher(path[6]).matches();
        }
        boolean references = "refs".equals(path[4]);
        boolean excerpt = "excerpt".equals(path[4]) || "comment-excerpt".equals(path[4]);
        return path.length == (references || excerpt ? 8 : 7)
                && UUID_PATH.matcher(path[5]).matches()
                && UUID_PATH.matcher(path[6]).matches()
                && (!references || TASK_KEYS.matcher(path[7]).matches())
                && (!excerpt || UUID_PATH.matcher(path[7]).matches());
    }

    /** Workspace, actor, action, from, to, cutoff, the last row of the page before (time and ID), limit. */
    private static boolean validAuditSlice(String[] path) {
        return path.length == 14 && UUID_PATH.matcher(path[5]).matches() && unsetOr(UUID_PATH, path[6])
                && unsetOr(AUDIT_ACTION, path[7]) && unsetOr(EPOCH_MICROS, path[8]) && unsetOr(EPOCH_MICROS, path[9])
                && EPOCH_MICROS.matcher(path[10]).matches()
                && unsetOr(EPOCH_MICROS, path[11]) && unsetOr(UUID_PATH, path[12])
                && NO_FILTER.equals(path[11]) == NO_FILTER.equals(path[12])
                && path[13].matches("[1-9][0-9]{0,2}") && Integer.parseInt(path[13]) <= MAX_AUDIT_ROWS;
    }

    private static boolean unsetOr(Pattern pattern, String argument) {
        return NO_FILTER.equals(argument) || pattern.matcher(argument).matches();
    }

    private static boolean isUuidList(String read) {
        return switch (read) {
            case "task-contexts", "active-task-contexts", "task-columns", "known-boards", "members", "known-members",
                    "member-names", "task-git", "task-deadlines" -> true;
            default -> false;
        };
    }

    static void writeProblem(HttpExchange exchange, int status, String title) throws IOException {
        byte[] body = """
                {"type":"about:blank","title":"%s","status":%d}
                """.formatted(title, status).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/problem+json");
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
    }

    static AutoCloseable serve(String owner, Function<String[], String> reader) {
        return serve(owner, reader, server -> {});
    }

    /** {@code others} may add contexts to the same private port. */
    static AutoCloseable serve(String owner, Function<String[], String> reader, Consumer<HttpServer> others) {
        byte[] key = Objects.requireNonNull(SplitRuntimeEndpoints.loadInternalHmacKey());
        try {
            var server = HttpServer.create(new InetSocketAddress(8083), 32);
            server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
            registerHandler(server, owner, key, reader);
            others.accept(server);
            server.start();
            return () -> server.stop(0);
        } catch (java.io.IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    static void registerHandler(HttpServer server, String owner, byte[] key, Function<String[], String> reader) {
        server.createContext("/reads/", exchange -> {
            try (exchange) {
                String path = exchange.getRequestURI().getRawPath();
                String[] p = path.split("/", -1);
                String signature = hmac(key, owner + path);
                try {
                    if (!"GET".equals(exchange.getRequestMethod()) || p.length < 6
                            || !matches(signature, exchange.getRequestHeaders().getFirst("X-Read"))
                            || !p[3].matches("[0-9]{10}")
                            || Math.abs(Instant.now().getEpochSecond() - Long.parseLong(p[3])) > 10
                            || !isAllowedRead(owner, p[2], p[4])) {
                        writeProblem(exchange, 403, "Forbidden");
                        return;
                    }
                    if (exchange.getRequestURI().getRawQuery() != null
                            || path.length() > (isUuidList(p[4]) ? 4000 : 1500) || !validArguments(p)) {
                        writeProblem(exchange, 400, "Bad Request");
                        return;
                    }
                    String result = reader.apply(p);
                    byte[] body = result.getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("X-Result", hmac(key, signature + result));
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                } catch (RuntimeException ex) {
                    writeProblem(exchange, 503, "Service Unavailable");
                }
            }
        });
    }
}
