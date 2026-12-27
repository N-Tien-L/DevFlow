package io.devflow.split.transport;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The exact fields of the two Board events that only Notification consumes. Board builds them and Notification reads
 * them with the same checks. An extra field is refused, so comment text can never travel in an event.
 */
public final class TaskAlertPayloads {

    public static final int MAX_MENTIONS = 10;
    /** In Unicode code points, as in the monolith. */
    public static final int MAX_EXCERPT = 160;
    private static final Pattern TASK_KEY = Pattern.compile("T-[0-9]{3,10}");

    private TaskAlertPayloads() {
    }

    /** {@code task.commented}. Notification reads the excerpt from Board. */
    public record Commented(UUID taskId, UUID commentId, String taskKey, UUID actorId, List<UUID> mentionedUserIds) {

        private static final Set<String> FIELDS =
                Set.of("taskId", "commentId", "taskKey", "actorId", "mentionedUserIds");

        public Commented {
            mentionedUserIds = List.copyOf(mentionedUserIds);
            if (taskId == null || commentId == null || actorId == null
                    || taskKey == null || !TASK_KEY.matcher(taskKey).matches()
                    || mentionedUserIds.size() > MAX_MENTIONS
                    || new HashSet<>(mentionedUserIds).size() != mentionedUserIds.size()) {
                throw new IllegalArgumentException("Invalid task.commented payload");
            }
        }

        public static Commented parse(JsonNode payload) {
            requireFields(payload, FIELDS);
            if (!payload.get("mentionedUserIds").isArray()) {
                throw new IllegalArgumentException("Mentions must be a list");
            }
            var mentions = new ArrayList<UUID>();
            payload.get("mentionedUserIds").forEach(mention -> mentions.add(id(mention)));
            return new Commented(id(payload.get("taskId")), id(payload.get("commentId")),
                    payload.get("taskKey").textValue(), id(payload.get("actorId")), mentions);
        }

        public String toJson() {
            ObjectNode payload = JsonNodeFactory.instance.objectNode()
                    .put("taskId", taskId.toString()).put("commentId", commentId.toString())
                    .put("taskKey", taskKey).put("actorId", actorId.toString());
            var mentions = payload.putArray("mentionedUserIds");
            mentionedUserIds.forEach(mention -> mentions.add(mention.toString()));
            return payload.toString();
        }
    }

    /** {@code task.watcher_subscribed}. It names one watcher and never the others. */
    public record WatcherSubscribed(UUID taskId, UUID watcherId, UUID actorId) {

        private static final Set<String> FIELDS = Set.of("taskId", "watcherId", "actorId");

        public WatcherSubscribed {
            if (taskId == null || watcherId == null || actorId == null) {
                throw new IllegalArgumentException("Invalid task.watcher_subscribed payload");
            }
        }

        public static WatcherSubscribed parse(JsonNode payload) {
            requireFields(payload, FIELDS);
            return new WatcherSubscribed(
                    id(payload.get("taskId")), id(payload.get("watcherId")), id(payload.get("actorId")));
        }

        public String toJson() {
            return JsonNodeFactory.instance.objectNode().put("taskId", taskId.toString())
                    .put("watcherId", watcherId.toString()).put("actorId", actorId.toString()).toString();
        }
    }

    /**
     * The start of a comment as plain text for an alert. Markup stays as typed because every reader escapes it.
     * Empty when nothing readable is left.
     */
    public static String excerptOf(String comment) {
        var text = new StringBuilder();
        comment.codePoints().filter(point -> !isUnsafe(point)).forEach(text::appendCodePoint);
        String clean = text.toString().strip();
        return clean.codePointCount(0, clean.length()) <= MAX_EXCERPT ? clean
                : clean.substring(0, clean.offsetByCodePoints(0, MAX_EXCERPT)).strip();
    }

    public static boolean isExcerpt(String text) {
        return !text.isBlank() && text.codePointCount(0, text.length()) <= MAX_EXCERPT
                && text.codePoints().noneMatch(TaskAlertPayloads::isUnsafe);
    }

    /** Control characters, and the direction overrides that can make text read as something else. */
    private static boolean isUnsafe(int point) {
        return Character.isISOControl(point) && point != '\n' && point != '\t'
                || point >= 0x202A && point <= 0x202E || point >= 0x2066 && point <= 0x2069;
    }

    private static void requireFields(JsonNode payload, Set<String> expected) {
        var present = new HashSet<String>();
        payload.fieldNames().forEachRemaining(present::add);
        if (!present.equals(expected)) {
            throw new IllegalArgumentException("Unexpected payload fields");
        }
    }

    /** Reads a canonical UUID. {@link UUID#fromString} alone also accepts shortened groups. */
    public static UUID id(JsonNode value) {
        String text = value == null ? null : value.textValue();
        if (text == null || text.length() != 36) {
            throw new IllegalArgumentException("Expected a UUID");
        }
        return UUID.fromString(text);
    }
}
