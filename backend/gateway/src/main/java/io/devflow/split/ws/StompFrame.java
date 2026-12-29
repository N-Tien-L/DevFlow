package io.devflow.split.ws;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/** STOMP 1.2 text frames. Of the supported client commands only SEND has a body. */
record StompFrame(String command, Map<String, String> headers, String body) {
    /** Holds a chat question of 2000 characters in any script. */
    static final int MAX_CLIENT_BYTES = 8192;

    static StompFrame parse(String frame) {
        if (frame.length() > MAX_CLIENT_BYTES || frame.getBytes(StandardCharsets.UTF_8).length > MAX_CLIENT_BYTES) {
            throw new IllegalArgumentException();
        }
        int first = 0;
        while (lineEnd(frame, first) > first) first = lineEnd(frame, first);
        if (first == frame.length()) return null; // A heartbeat contains only end-of-line octets.
        int separator = frame.indexOf('\n', first);
        while (separator >= 0 && lineEnd(frame, separator + 1) == separator + 1) {
            separator = frame.indexOf('\n', separator + 1);
        }
        int end = frame.indexOf('\0');
        if (separator < 0 || end < lineEnd(frame, separator + 1)
                || !frame.substring(end + 1).replace("\r\n", "\n").chars().allMatch(c -> c == '\n')) {
            throw new IllegalArgumentException();
        }
        // Only the header lines are normalized. The body stays as it was counted.
        String body = frame.substring(lineEnd(frame, separator + 1), end);
        String text = frame.substring(first, separator + 1).replace("\r\n", "\n");
        String[] lines = text.split("\n");
        String command = lines[0];
        if (command.isEmpty() || !command.chars().allMatch(c -> c >= 'A' && c <= 'Z')) {
            throw new IllegalArgumentException();
        }
        // STOMP is the other name of CONNECT, and 1.2 leaves the headers of that frame unescaped.
        boolean escapeHeaders = !"CONNECT".equals(command) && !"STOMP".equals(command);
        var headers = new LinkedHashMap<String, String>();
        for (int i = 1; i < lines.length; i++) {
            String line = lines[i];
            int colon = line.indexOf(':');
            if (colon < 1 || line.indexOf('\r') >= 0) throw new IllegalArgumentException();
            String name = decode(line.substring(0, colon), escapeHeaders);
            String value = decode(line.substring(colon + 1), escapeHeaders);
            if ("Authorization".equalsIgnoreCase(name)) {
                if (headers.putIfAbsent("Authorization", value) != null) {
                    // The credential gate rejects any ambiguous bearer, including case variants.
                    headers.put("Authorization", "");
                }
            } else {
                headers.putIfAbsent(name, value); // STOMP 1.2 uses the first occurrence.
            }
        }
        String length = headers.get("content-length");
        int bytes = body.getBytes(StandardCharsets.UTF_8).length;
        if (length != null && !Integer.toString(bytes).equals(length) || bytes > 0 && !"SEND".equals(command)) {
            throw new IllegalArgumentException();
        }
        return new StompFrame(command, Map.copyOf(headers), body);
    }

    /** The position after the end of line at {@code from}, or {@code from} when there is none. */
    private static int lineEnd(String frame, int from) {
        int feed = from < frame.length() && frame.charAt(from) == '\r' ? from + 1 : from;
        return feed < frame.length() && frame.charAt(feed) == '\n' ? feed + 1 : from;
    }

    private static String decode(String header, boolean escaped) {
        if (!escaped) return header;
        var result = new StringBuilder(header.length());
        for (int i = 0; i < header.length(); i++) {
            char c = header.charAt(i);
            if (c == ':') throw new IllegalArgumentException();
            if (c == '\\') {
                if (++i == header.length()) throw new IllegalArgumentException();
                c = switch (header.charAt(i)) {
                    case 'c' -> ':';
                    case 'n' -> '\n';
                    case 'r' -> '\r';
                    case '\\' -> '\\';
                    default -> throw new IllegalArgumentException();
                };
            }
            result.append(c);
        }
        return result.toString();
    }

    static String encode(String command, Map<String, String> headers, String body) {
        var result = new StringBuilder(command).append('\n');
        headers.forEach((name, value) -> result.append(name).append(':').append(escape(value)).append('\n'));
        return result.append('\n').append(body).append('\0').toString();
    }

    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\r", "\\r").replace("\n", "\\n").replace(":", "\\c");
    }
}
