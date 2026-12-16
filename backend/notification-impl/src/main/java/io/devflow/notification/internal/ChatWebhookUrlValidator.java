package io.devflow.notification.internal;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Locale;

/**
 * Admission and connect-time validation for workspace chat webhook URLs (design D5, D6, D6a).
 *
 * <p>Rules: HTTPS only, no user-info, no fragment, port absent or 443, at most 2048 characters, no
 * control characters or percent-encoded control bytes, no {@code .}/{@code ..} path segments, a host
 * that matches the selected platform's configured allow-list (when enabled), and a DNS answer whose
 * every address is public. A rejection is a 400 {@code WEBHOOK_TARGET_BLOCKED} that names only the
 * platform: it never echoes the URL, its path, its host or the configured allow-list patterns.
 *
 * <p>Wired in {@link ChatWebhookTransportConfiguration}; constructed directly in unit tests.
 */
class ChatWebhookUrlValidator {
    static final int MAX_LENGTH = 2048;
    private static final int MAX_HOST_LENGTH = 253;

    /** Resolves a host name; production uses the deadline-bounded {@link ChatWebhookDnsResolver}. */
    @FunctionalInterface
    interface HostResolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    /** A URL that passed every rule; the mask is the only value that may be shown to a client. */
    record Target(URI uri, String host, String maskedUrl) {
        @Override
        public String toString() {
            return "Target[host=" + host + ", maskedUrl=" + maskedUrl + "]";
        }
    }

    private final NotificationWebhookProperties properties;
    private final HostResolver resolver;

    ChatWebhookUrlValidator(NotificationWebhookProperties properties, HostResolver resolver) {
        this.properties = properties;
        this.resolver = resolver;
    }

    /** Full admission: shape, allow-list and DNS. */
    Target validate(ChatWebhookPlatform platform, String url) {
        URI uri = validateShape(platform, url).uri();
        String host = normalizedHost(uri);
        verifyAddresses(host);
        return new Target(uri, host, ChatWebhookUrlMasker.mask(uri));
    }

    /** Connect-time revalidation: shape and allow-list only; the pinned resolver owns the DNS check. */
    Target validateShape(ChatWebhookPlatform platform, String url) {
        if (platform == null) {
            throw blocked("Webhook platform is required.");
        }
        if (url == null || url.isBlank()) {
            throw blocked("Webhook URL is required.");
        }
        if (url.length() > MAX_LENGTH) {
            throw blocked("Webhook URL is too long.");
        }
        rejectControlCharacters(url);
        URI uri;
        try {
            uri = URI.create(url.trim());
        } catch (IllegalArgumentException ex) {
            // Never chain the cause: URI.create's message contains the raw URL.
            throw blocked("Webhook URL is invalid.");
        }
        return validateShape(platform, uri);
    }

    /** Connect-time revalidation of an already-parsed URI. */
    Target validateShape(ChatWebhookPlatform platform, URI uri) {
        if (platform == null) {
            throw blocked("Webhook platform is required.");
        }
        if (uri == null) {
            throw blocked("Webhook URL is required.");
        }
        if (uri.isOpaque() || !"https".equalsIgnoreCase(uri.getScheme())) {
            throw blocked("Webhook URL must use HTTPS.");
        }
        if (uri.getRawUserInfo() != null) {
            throw blocked("Webhook URL must not contain credentials.");
        }
        if (uri.getRawFragment() != null) {
            throw blocked("Webhook URL must not contain a fragment.");
        }
        if (uri.getPort() != -1 && uri.getPort() != 443) {
            throw blocked("Webhook URL must use port 443.");
        }
        String host = normalizedHost(uri);
        if (host.isEmpty() || host.length() > MAX_HOST_LENGTH) {
            throw blocked("Webhook URL is invalid.");
        }
        rejectTraversal(uri.getRawPath());
        if (properties.isHostAllowListEnabled() && !hostAllowed(platform, host)) {
            throw blocked("Webhook URL host is not allowed for " + platform + ".");
        }
        return new Target(uri, host, ChatWebhookUrlMasker.mask(uri));
    }

    private void verifyAddresses(String host) {
        InetAddress[] addresses;
        if (ChatWebhookAddressPolicy.isLiteral(host)) {
            InetAddress literal = ChatWebhookAddressPolicy.literal(host);
            addresses = literal == null ? new InetAddress[0] : new InetAddress[] {literal};
        } else {
            try {
                addresses = resolver.resolve(host);
            } catch (UnknownHostException | RuntimeException ex) {
                throw blocked("Webhook URL target could not be resolved.");
            }
        }
        if (addresses == null || addresses.length == 0) {
            throw blocked("Webhook URL target could not be resolved.");
        }
        for (InetAddress address : addresses) {
            if (!ChatWebhookAddressPolicy.isPublic(address)) {
                throw blocked("Webhook URL target is not permitted.");
            }
        }
    }

    private boolean hostAllowed(ChatWebhookPlatform platform, String host) {
        List<String> patterns = properties.allowedHostsFor(platform);
        for (String pattern : patterns) {
            if (pattern == null || pattern.isBlank()) {
                continue;
            }
            String normalized = pattern.trim().toLowerCase(Locale.ROOT);
            if (normalized.startsWith("*.")) {
                String suffix = normalized.substring(1);
                if (host.length() > suffix.length() && host.endsWith(suffix)) {
                    return true;
                }
            } else if (host.equals(normalized)) {
                return true;
            }
        }
        return false;
    }

    private static String normalizedHost(URI uri) {
        String host = uri.getHost();
        if (host == null) {
            return "";
        }
        String normalized = host.toLowerCase(Locale.ROOT);
        if (normalized.startsWith("[") && normalized.endsWith("]")) {
            normalized = normalized.substring(1, normalized.length() - 1);
        }
        while (normalized.endsWith(".")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    private static void rejectControlCharacters(String url) {
        for (int i = 0; i < url.length(); i++) {
            char c = url.charAt(i);
            if (c < 0x20 || c == 0x7f) {
                throw blocked("Webhook URL must not contain control characters.");
            }
        }
        String lower = url.toLowerCase(Locale.ROOT);
        for (int i = 0; i + 2 < lower.length(); i++) {
            if (lower.charAt(i) != '%') {
                continue;
            }
            int high = Character.digit(lower.charAt(i + 1), 16);
            int low = Character.digit(lower.charAt(i + 2), 16);
            if (high < 0 || low < 0) {
                continue;
            }
            int decoded = (high << 4) | low;
            if (decoded < 0x20 || decoded == 0x7f) {
                throw blocked("Webhook URL must not contain control characters.");
            }
        }
    }

    private static void rejectTraversal(String rawPath) {
        if (rawPath == null || rawPath.isEmpty()) {
            return;
        }
        for (String segment : rawPath.split("/", -1)) {
            String decoded = segment.toLowerCase(Locale.ROOT)
                    .replace("%2e", ".")
                    .replace("%2f", "/")
                    .replace("%5c", "\\");
            if (decoded.equals(".") || decoded.equals("..") || decoded.contains("/") || decoded.contains("\\")) {
                throw blocked("Webhook URL must not contain path traversal.");
            }
        }
    }

    private static ChatWebhookException blocked(String message) {
        return new ChatWebhookException(400, ChatWebhookException.TARGET_BLOCKED, message);
    }
}
