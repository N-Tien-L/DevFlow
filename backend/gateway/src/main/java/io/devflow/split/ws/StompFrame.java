package io.devflow.split.ws;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/** STOMP 1.2 text frames. The supported client commands have no body. */
record StompFrame(String command, Map<String, String> headers) {
    static final int MAX_CLIENT_BYTES = 8192;

    static StompFrame parse(String frame) {
        if (frame.length() > MAX_CLIENT_BYTES || frame.getBytes(StandardCharsets.UTF_8).length > MAX_CLIENT_BYTES) {
            throw new IllegalArgumentException();
        }
        String text = frame.replace("\r\n", "\n");
        int first = 0;
        while (first < text.length() && text.charAt(first) == '\n') first++;
        if (first == text.length()) return null; // A heartbeat contains only end-of-line octets.
        int separator = text.indexOf("\n\n", first);
        int end = text.indexOf('\0');
        if (separator < 0 || separator + 2 != end || !text.substring(end + 1).chars().allMatch(c -> c == '\n')) {
            throw new IllegalArgumentException();
        }
        String[] lines = text.substring(first, separator).split("\n");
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
        if (length != null && !"0".equals(length)) throw new IllegalArgumentException();
        return new StompFrame(command, Map.copyOf(headers));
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
