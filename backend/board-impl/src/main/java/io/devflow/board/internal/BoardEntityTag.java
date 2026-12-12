package io.devflow.board.internal;

import java.util.UUID;
import java.util.regex.Pattern;

/** Strict strong validators for the new conditional Board writes. */
final class BoardEntityTag {
    private static final Pattern STRONG = Pattern.compile(
            "\"(task|comment)-([0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12})-v([0-9]{1,19})\"");

    private BoardEntityTag() {
    }

    static long require(String header, String kind, UUID id) {
        if (header == null) {
            throw BoardApiException.preconditionRequired();
        }
        var matcher = STRONG.matcher(header);
        if (matcher.matches() && kind.equals(matcher.group(1)) && id.toString().equalsIgnoreCase(matcher.group(2))) {
            try {
                return Long.parseLong(matcher.group(3));
            } catch (NumberFormatException ignored) {
                // Outside the range of a persisted version.
            }
        }
        throw BoardApiException.badRequest("INVALID_IF_MATCH", "If-Match must contain the current strong ETag.");
    }
}
