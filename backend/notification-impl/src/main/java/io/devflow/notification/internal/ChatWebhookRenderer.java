package io.devflow.notification.internal;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Renders one normalized alert into the provider's native message envelope (T-063, design D11).
 *
 * <p>Every interpolated string is neutralised and truncated before it reaches the builder, and the
 * payload is serialized by Jackson so hostile input can never break the provider's JSON. The render
 * path never touches the credential: callers pass a {@link ChatWebhookMessage} that carries no URL
 * beyond the public repository/PR link, and the DevFlow deep link is derived from configuration.
 */
class ChatWebhookRenderer {
    /** Matches the {@code payload} CHECK constraint on {@code chat_webhook_deliveries}. */
    static final int MAX_PAYLOAD_CHARS = 16_384;

    private static final int WORKSPACE_LIMIT = 120;
    private static final int TITLE_LIMIT = 180;
    private static final int SUMMARY_LIMIT = 600;
    private static final int REPOSITORY_LIMIT = 140;
    private static final int LINK_LIMIT = 512;
    private static final int FALLBACK_TITLE_LIMIT = 120;
    private static final int FALLBACK_SUMMARY_LIMIT = 300;

    /** Discord then notifies nobody, whatever a text contains. */
    private static final Map<String, Object> NO_MENTIONS = Map.of("parse", List.of());

    private static final Pattern MENTION = Pattern.compile(
            "(?i)@(channel|here|everyone)\\b|<!((?:channel|here|everyone))>|<@[!&]?\\d+>|@everyone");
    private static final Pattern ANGLE_TAG = Pattern.compile("<[^<>]{0,200}>");
    private static final Pattern CONTROL = Pattern.compile("\\p{Cntrl}");

    private final ObjectMapper json;
    private final URI origin;

    ChatWebhookRenderer(ObjectMapper json, String frontendBaseUrl) {
        this.json = json;
        this.origin = baseUri(frontendBaseUrl);
    }

    String render(ChatWebhookPlatform platform, ChatWebhookMessage message) {
        if (platform == null || message == null) {
            throw new IllegalArgumentException("A webhook platform and message are required.");
        }
        Map<String, Object> envelope = switch (platform) {
            case SLACK -> slack(message);
            case DISCORD -> discord(message);
            case TEAMS -> teams(message);
        };
        String payload = serialize(envelope);
        return payload.length() <= MAX_PAYLOAD_CHARS ? payload : serialize(bounded(platform, message));
    }

    /** One clearly marked DevFlow sample message for the admin Test button (Task 3.4). */
    String renderTest(ChatWebhookPlatform platform, ChatWebhookMessage message) {
        var sample = new ChatWebhookMessage(message.family(), message.workspaceName(), message.boardId(),
                message.taskId(), "Test message: " + message.taskTitle(), message.repository(),
                message.repositoryLink(), "This is a DevFlow test message. No action is needed.");
        return render(platform, sample);
    }

    /** The deep link every message carries: {@code {base}/boards/{boardId}?task={taskId}}. */
    URI deepLink(ChatWebhookMessage message) {
        if (message.boardId() == null || message.taskId() == null) {
            return origin.resolve("/boards");
        }
        String tab = message.family() == ChatWebhookEventFamily.CI_FAILURE ? "&tab=ai" : "";
        return origin.resolve("/boards/" + message.boardId() + "?task=" + message.taskId() + tab);
    }

    private Map<String, Object> slack(ChatWebhookMessage message) {
        String family = family(message);
        String title = title(message);
        String summary = summary(message);
        String deepLink = deepLink(message).toASCIIString();
        String fallback = elide(family + " in " + workspace(message) + ": " + title, FALLBACK_SUMMARY_LIMIT);
        List<Object> blocks = new ArrayList<>();
        blocks.add(Map.of("type", "header",
                "text", Map.of("type", "plain_text", "text", elide(family + " \u00b7 " + workspace(message),
                        FALLBACK_TITLE_LIMIT), "emoji", false)));
        blocks.add(section("*" + title + "*\n" + summary));
        List<Map<String, Object>> facts = facts(message);
        if (!facts.isEmpty()) {
            blocks.add(Map.of("type", "section", "fields", railSections(facts)));
        }
        blocks.add(Map.of("type", "actions", "elements", List.of(
                Map.of("type", "button", "text", Map.of("type", "plain_text", "text", "Open in DevFlow"),
                        "url", deepLink))));
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("text", fallback);
        envelope.put("blocks", blocks);
        return envelope;
    }

    private Map<String, Object> discord(ChatWebhookMessage message) {
        String family = family(message);
        String title = title(message);
        String summary = summary(message);
        String deepLink = deepLink(message).toASCIIString();
        List<Object> fields = new ArrayList<>();
        String taskId = message.taskId() == null ? "none" : message.taskId().toString();
        fields.add(Map.of("name", "Workspace", "value", workspace(message), "inline", true));
        fields.add(Map.of("name", "Task", "value", "`" + taskId + "`", "inline", true));
        String repository = safe(message.repository(), REPOSITORY_LIMIT);
        if (!repository.isEmpty()) {
            fields.add(Map.of("name", "Repository", "value", repository, "inline", false));
        }
        String repositoryLink = safeLink(message.repositoryLink());
        if (!repositoryLink.isEmpty()) {
            fields.add(Map.of("name", "Pull request", "value", repositoryLink, "inline", false));
        }
        Map<String, Object> embed = new LinkedHashMap<>();
        embed.put("title", title);
        embed.put("description", summary);
        embed.put("url", deepLink);
        embed.put("color", discordColor(family));
        embed.put("fields", fields);
        Map<String, Object> footer = new LinkedHashMap<>();
        footer.put("text", "DevFlow \u00b7 " + family);
        embed.put("footer", footer);
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("content", elide(family + " \u00b7 " + workspace(message) + " \u00b7 " + title,
                FALLBACK_TITLE_LIMIT));
        envelope.put("embeds", List.of(embed));
        envelope.put("allowed_mentions", NO_MENTIONS);
        return envelope;
    }

    private Map<String, Object> teams(ChatWebhookMessage message) {
        String family = family(message);
        String title = title(message);
        String summary = summary(message);
        String deepLink = deepLink(message).toASCIIString();
        List<Object> facts = new ArrayList<>();
        facts.add(fact("Workspace", workspace(message)));
        facts.add(fact("Event", family));
        facts.add(fact("Task", message.taskId() == null ? "none" : message.taskId().toString()));
        String repository = safe(message.repository(), REPOSITORY_LIMIT);
        if (!repository.isEmpty()) {
            facts.add(fact("Repository", repository));
        }
        String repositoryLink = safeLink(message.repositoryLink());
        if (!repositoryLink.isEmpty()) {
            facts.add(fact("Pull request", repositoryLink));
        }
        Map<String, Object> section = new LinkedHashMap<>();
        section.put("activityTitle", title);
        section.put("activitySubtitle", family + " \u00b7 " + workspace(message));
        section.put("text", summary);
        section.put("facts", facts);
        section.put("potentialAction", List.of(Map.of(
                "@type", "OpenUri",
                "name", "Open in DevFlow",
                "targets", List.of(Map.of("os", "default", "uri", deepLink)))));
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("@type", "MessageCard");
        envelope.put("@context", "https://schema.org/extensions");
        envelope.put("summary", elide(family + " \u00b7 " + workspace(message), FALLBACK_TITLE_LIMIT));
        envelope.put("themeColor", color(family));
        envelope.put("sections", List.of(section));
        return envelope;
    }

    /**
     * Last-resort envelope for a message whose interpolated strings were capped but whose escape
     * inflation still exceeds the delivery column: it keeps the identifying facts and the deep link.
     */
    private Map<String, Object> bounded(ChatWebhookPlatform platform, ChatWebhookMessage message) {
        String family = family(message);
        String workspace = workspace(message);
        String deepLink = deepLink(message).toASCIIString();
        String shortTitle = elide(title(message), 60);
        return switch (platform) {
            case SLACK -> {
                Map<String, Object> envelope = new LinkedHashMap<>();
                envelope.put("text", elide(family + " in " + workspace + ": " + shortTitle, 200));
                envelope.put("blocks", List.of(
                        section("*" + shortTitle + "*\n" + family + " \u00b7 " + message.taskId()),
                        Map.of("type", "actions", "elements", List.of(Map.of("type", "button",
                                "text", Map.of("type", "plain_text", "text", "Open in DevFlow"),
                                "url", deepLink)))));
                yield envelope;
            }
            case DISCORD -> {
                String taskId = message.taskId() == null ? "none" : message.taskId().toString();
                Map<String, Object> embed = new LinkedHashMap<>();
                embed.put("title", shortTitle);
                embed.put("url", deepLink);
                embed.put("color", discordColor(family));
                embed.put("fields", List.of(
                        Map.of("name", "Workspace", "value", workspace, "inline", true),
                        Map.of("name", "Task", "value", "`" + taskId + "`", "inline", true)));
                Map<String, Object> envelope = new LinkedHashMap<>();
                envelope.put("embeds", List.of(embed));
                envelope.put("allowed_mentions", NO_MENTIONS);
                yield envelope;
            }
            case TEAMS -> {
                String taskId = message.taskId() == null ? "none" : message.taskId().toString();
                Map<String, Object> section = new LinkedHashMap<>();
                section.put("activityTitle", shortTitle);
                section.put("activitySubtitle", family + " \u00b7 " + workspace);
                section.put("facts", List.of(fact("Task", taskId)));
                section.put("potentialAction", List.of(Map.of("@type", "OpenUri", "name", "Open in DevFlow",
                        "targets", List.of(Map.of("os", "default", "uri", deepLink)))));
                Map<String, Object> envelope = new LinkedHashMap<>();
                envelope.put("@type", "MessageCard");
                envelope.put("@context", "https://schema.org/extensions");
                envelope.put("summary", elide(family + " \u00b7 " + workspace, 120));
                envelope.put("themeColor", color(family));
                envelope.put("sections", List.of(section));
                yield envelope;
            }
        };
    }

    private static Map<String, Object> section(String text) {
        return Map.of("type", "section", "text", Map.of("type", "mrkdwn", "text", text));
    }

    private static List<Object> railSections(List<Map<String, Object>> facts) {
        List<Object> fields = new ArrayList<>(facts.size());
        for (Map<String, Object> fact : facts) {
            fields.add(Map.of("type", "mrkdwn", "text", "*" + fact.get("name") + "*\n" + fact.get("value")));
        }
        return fields;
    }

    private List<Map<String, Object>> facts(ChatWebhookMessage message) {
        List<Map<String, Object>> facts = new ArrayList<>();
        facts.add(fact("Workspace", workspace(message)));
        facts.add(fact("Task", message.taskId() == null ? "" : message.taskId().toString()));
        String repository = safe(message.repository(), REPOSITORY_LIMIT);
        if (!repository.isEmpty()) {
            facts.add(fact("Repository", repository));
        }
        String repositoryLink = safeLink(message.repositoryLink());
        if (!repositoryLink.isEmpty()) {
            facts.add(fact("Pull request", repositoryLink));
        }
        return facts;
    }

    private static Map<String, Object> fact(String name, String value) {
        return Map.of("name", name, "value", value);
    }

    private static String color(String family) {
        return switch (family) {
            case "CI failure" -> "D92D20";
            case "Pull request opened" -> "1570EF";
            case "Pull request merged" -> "039855";
            default -> "DC6803";
        };
    }

    private static int discordColor(String family) {
        return Integer.parseInt(color(family), 16);
    }

    private static String family(ChatWebhookMessage message) {
        return message.family() == null ? "DevFlow alert" : message.family().label();
    }

    private static String title(ChatWebhookMessage message) {
        return neutralise(message.taskTitle(), TITLE_LIMIT, "Untitled task");
    }

    private static String summary(ChatWebhookMessage message) {
        return neutralise(message.summary(), SUMMARY_LIMIT, "No additional detail.");
    }

    private static String workspace(ChatWebhookMessage message) {
        return neutralise(message.workspaceName(), WORKSPACE_LIMIT, "Workspace");
    }

    private String safeLink(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        try {
            URI uri = URI.create(value.trim());
            String scheme = uri.getScheme();
            if (scheme == null || uri.getRawUserInfo() != null) {
                return "";
            }
            String lowered = scheme.toLowerCase(Locale.ROOT);
            if (!lowered.equals("https") && !lowered.equals("http")) {
                return "";
            }
            if (uri.getHost() == null || value.length() > LINK_LIMIT) {
                return "";
            }
            return value.trim();
        } catch (IllegalArgumentException ex) {
            // Never chain: URI.create's message contains the raw value.
            return "";
        }
    }

    /**
     * Neutralises chat mentions and markup, strips control characters, and truncates on a code point
     * boundary. Task text is attacker-controlled, so it is treated as plain text, never markup.
     */
    private static String neutralise(String value, int limit, String fallback) {
        String cleaned = safe(value, limit);
        if (cleaned.isEmpty()) {
            return fallback;
        }
        return MENTION.matcher(cleaned).replaceAll(match -> {
            String keyword = match.group(1) != null ? match.group(1) : match.group(2);
            return keyword == null ? "(mention removed)" : keyword.toLowerCase(Locale.ROOT) + " (mention removed)";
        }).replace("<!", "&lt;!").replace("<", "&lt;").replace(">", "&gt;");
    }

    /** Removes control characters and collision-prone markup, then truncates to {@code limit}. */
    private static String safe(String value, int limit) {
        if (value == null || value.isBlank()) {
            return "";
        }
        String cleaned = CONTROL.matcher(value.replace('`', '\'').replace("*", "'").replace("_", " ")
                        .replace('[', '(').replace(']', ')').replace('~', '-').replace('|', '/').replace('\\', '/'))
                .replaceAll(" ").trim();
        cleaned = ANGLE_TAG.matcher(cleaned).replaceAll(" ");
        cleaned = cleaned.replaceAll("\\s{2,}", " ").trim();
        return elide(cleaned, limit);
    }

    /** Truncates on a code point boundary so a surrogate pair is never split. */
    private static String elide(String value, int limit) {
        if (value == null) {
            return "";
        }
        if (value.length() <= limit) {
            return value;
        }
        int end = limit - 1;
        if (end > 0 && Character.isHighSurrogate(value.charAt(end - 1))) {
            end--;
        }
        return value.substring(0, Math.max(0, end)) + "\u2026";
    }

    private String serialize(Map<String, Object> envelope) {
        try {
            return json.writeValueAsString(envelope);
        } catch (JsonProcessingException ex) {
            // The envelope holds only strings, numbers and collections; a failure here is a bug, and
            // the message must not leak into the exception.
            throw new IllegalStateException("Chat webhook payload could not be serialized.");
        }
    }

    private static URI baseUri(String frontendBaseUrl) {
        String configured = frontendBaseUrl == null || frontendBaseUrl.isBlank()
                ? "http://localhost:5173" : frontendBaseUrl.trim();
        while (configured.endsWith("/")) {
            configured = configured.substring(0, configured.length() - 1);
        }
        try {
            URI uri = URI.create(configured);
            if (uri.getScheme() == null || uri.getHost() == null) {
                throw new IllegalArgumentException("Invalid notification frontend origin");
            }
            return URI.create(configured + "/");
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Invalid notification frontend origin");
        }
    }
}
