package io.devflow.notification.internal;

import java.net.URI;

/**
 * Derives the display-only mask stored with a destination (design D5).
 *
 * <p>Shape: {@code scheme://host/<first-path-segment>/(U+2026)/****<last4>}. The mask keeps the provider
 * host and the first path segment so an administrator recognises the channel, and nothing else: it must
 * never be reversible into the credential by anything a client receives. The mask is computed on write
 * and never re-derived from the plaintext on read paths.
 */
final class ChatWebhookUrlMasker {
    private static final String ELLIPSIS = "\u2026";
    private static final int LAST_CHARS = 4;
    private static final int COLUMN_LIMIT = 255;
    private static final int HOST_LIMIT = 253;

    private ChatWebhookUrlMasker() {
    }

    static String mask(URI url) {
        if (url == null || url.getHost() == null) {
            throw new ChatWebhookException(400, ChatWebhookException.TARGET_BLOCKED,
                    "Webhook URL is invalid.");
        }
        String host = url.getHost();
        if (host.length() > HOST_LIMIT) {
            host = host.substring(0, HOST_LIMIT);
        }
        String first = firstPathSegment(url.getRawPath());
        String tail = lastCharacters(url.getRawPath());
        String path = (first.isEmpty() ? "" : first + "/") + ELLIPSIS + "/****" + tail;
        String masked = url.getScheme() + "://" + host + "/" + path;
        return masked.length() <= COLUMN_LIMIT ? masked : masked.substring(0, COLUMN_LIMIT);
    }

    private static String firstPathSegment(String rawPath) {
        if (rawPath == null) {
            return "";
        }
        String trimmed = rawPath.startsWith("/") ? rawPath.substring(1) : rawPath;
        int slash = trimmed.indexOf('/');
        // Only reveal a prefix segment when a deeper path segment holds the secret token.
        if (slash < 0) {
            return "";
        }
        return sanitize(trimmed.substring(0, slash));
    }

    /** Only unreserved URL characters survive, so a mask can never carry a query, fragment or credential. */
    private static String sanitize(String value) {
        StringBuilder clean = new StringBuilder(Math.min(value.length(), 64));
        for (int i = 0; i < value.length() && clean.length() < 64; i++) {
            char c = value.charAt(i);
            boolean unreserved = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '-' || c == '.' || c == '_' || c == '~';
            if (unreserved) {
                clean.append(c);
            }
        }
        return clean.toString();
    }

    private static String lastCharacters(String rawPath) {
        String trimmed = rawPath == null ? "" : rawPath;
        while (trimmed.endsWith("/") && !trimmed.isEmpty()) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        int slash = trimmed.lastIndexOf('/');
        String last = slash < 0 ? trimmed : trimmed.substring(slash + 1);
        if (last.length() <= LAST_CHARS) {
            return "";
        }
        return sanitize(last.substring(last.length() - LAST_CHARS));
    }
}
