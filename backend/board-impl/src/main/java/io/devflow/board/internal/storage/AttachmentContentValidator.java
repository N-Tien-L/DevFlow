package io.devflow.board.internal.storage;

import io.devflow.board.internal.BoardApiException;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Enforces filename sanitization, allowlisted MIME validation, magic-byte inspection,
 * and executable / active web content blocking for task attachments (T-067).
 */
@Component
public class AttachmentContentValidator {

    public static final int HEADER_INSPECTION_BYTES = 4096;
    private static final int MAX_SANITIZED_FILENAME_LENGTH = 200;

    private static final Set<String> SAFE_RASTER_IMAGE_MIMES = Set.of(
            "image/png",
            "image/jpeg",
            "image/gif",
            "image/webp"
    );

    private static final Set<String> ZIP_CONTAINER_MIMES = Set.of(
            "application/zip",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
    );

    private static final Set<String> TEXT_MIMES = Set.of(
            "text/plain",
            "text/csv",
            "text/markdown",
            "application/json"
    );

    private static final Set<String> ALLOWED_MIMES = Set.of(
            "image/png",
            "image/jpeg",
            "image/gif",
            "image/webp",
            "application/pdf",
            "application/zip",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "text/plain",
            "text/csv",
            "text/markdown",
            "application/json"
    );

    private static final Set<String> BLOCKED_ACTIVE_MIMES = Set.of(
            "application/x-msdownload",
            "application/x-msdos-program",
            "application/x-dosexec",
            "application/x-executable",
            "application/x-elf",
            "application/x-mach-binary",
            "application/x-sharedlib",
            "application/x-sh",
            "application/x-shellscript",
            "text/x-shellscript",
            "application/x-bat",
            "application/x-csh",
            "application/x-msi",
            "application/java-archive",
            "application/x-java-archive",
            "text/html",
            "application/xhtml+xml",
            "image/svg+xml",
            "text/javascript",
            "application/javascript",
            "application/x-javascript",
            "application/ecmascript",
            "text/ecmascript"
    );

    private static final Set<String> BLOCKED_EXTENSIONS = Set.of(
            "exe", "dll", "bat", "cmd", "com", "msi", "scr", "pif", "cpl", "msp",
            "sh", "bash", "zsh", "ksh", "csh", "ps1", "psm1", "vbs", "vbe", "wsf", "wsh",
            "js", "mjs", "cjs", "jsx", "ts", "tsx",
            "html", "htm", "xhtml", "shtml", "mhtml", "svg", "svgz", "hta",
            "jar", "war", "ear", "class", "jnlp",
            "elf", "so", "dylib", "app", "apk", "dmg", "iso", "bin",
            "php", "phtml", "jsp", "jspx", "asp", "aspx", "cgi", "pl", "py", "rb"
    );

    private static final Pattern MULTIPLE_SPACES = Pattern.compile("\\s+");
    private static final Pattern MULTIPLE_DOTS = Pattern.compile("\\.{2,}");
    private static final byte[] PNG_MAGIC = {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
    private static final byte[] JPEG_MAGIC = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF};
    private static final byte[] GIF87_MAGIC = {'G', 'I', 'F', '8', '7', 'a'};
    private static final byte[] GIF89_MAGIC = {'G', 'I', 'F', '8', '9', 'a'};
    private static final byte[] PDF_MAGIC = {'%', 'P', 'D', 'F', '-'};
    private static final byte[] ZIP_LOCAL_MAGIC = {0x50, 0x4B, 0x03, 0x04};
    private static final byte[] ZIP_EMPTY_MAGIC = {0x50, 0x4B, 0x05, 0x06};
    private static final byte[] ZIP_SPANNED_MAGIC = {0x50, 0x4B, 0x07, 0x08};

    private static final byte[] MZ_MAGIC = {0x4D, 0x5A};
    private static final byte[] ELF_MAGIC = {0x7F, 0x45, 0x4C, 0x46};
    private static final byte[][] MACHO_MAGICS = {
            {(byte) 0xFE, (byte) 0xED, (byte) 0xFA, (byte) 0xCE},
            {(byte) 0xFE, (byte) 0xED, (byte) 0xFA, (byte) 0xCF},
            {(byte) 0xCE, (byte) 0xFA, (byte) 0xED, (byte) 0xFE},
            {(byte) 0xCF, (byte) 0xFA, (byte) 0xED, (byte) 0xFE},
            {(byte) 0xCA, (byte) 0xFE, (byte) 0xBA, (byte) 0xBE},
            {(byte) 0xBE, (byte) 0xBA, (byte) 0xFE, (byte) 0xCA}
    };

    public record ValidatedPresignMetadata(String sanitizedFilename, String contentType, long byteSize) {
    }

    public ValidatedPresignMetadata validatePresignMetadata(
            String rawFilename, String rawContentType, Long byteSize, long maxFileBytes) {
        if (byteSize == null || byteSize <= 0) {
            throw BoardApiException.badRequest("INVALID_FILE_SIZE", "File size must be a positive number of bytes.");
        }
        if (byteSize > maxFileBytes) {
            throw BoardApiException.payloadTooLarge("FILE_TOO_LARGE",
                    "File exceeds the maximum allowed size of " + maxFileBytes + " bytes.");
        }

        String sanitizedFilename = sanitizeFilename(rawFilename);
        String extension = extractExtension(sanitizedFilename);
        if (extension != null && BLOCKED_EXTENSIONS.contains(extension)) {
            throw BoardApiException.badRequest("EXECUTABLE_FILE_REJECTED",
                    "Executable and active script/web files are not allowed as attachments.");
        }

        String normalizedMime = normalizeMime(rawContentType);
        if (normalizedMime == null) {
            throw BoardApiException.badRequest("INVALID_CONTENT_TYPE", "A valid contentType is required.");
        }
        if (BLOCKED_ACTIVE_MIMES.contains(normalizedMime)) {
            throw BoardApiException.badRequest("EXECUTABLE_FILE_REJECTED",
                    "Executable and active script/web files are not allowed as attachments.");
        }
        if (!ALLOWED_MIMES.contains(normalizedMime)) {
            throw BoardApiException.badRequest("UNSUPPORTED_FILE_TYPE",
                    "This file type is not supported for task attachments.");
        }

        return new ValidatedPresignMetadata(sanitizedFilename, normalizedMime, byteSize);
    }

    /** Strips path traversal, control chars, quotes, and unsafe separators while keeping readable names. */
    public String sanitizeFilename(String raw) {
        if (raw == null || raw.isBlank()) {
            throw BoardApiException.badRequest("INVALID_FILENAME", "filename is required.");
        }
        String normalizedSlashes = raw.replace('\\', '/');
        int lastSlash = normalizedSlashes.lastIndexOf('/');
        String baseName = lastSlash >= 0 ? normalizedSlashes.substring(lastSlash + 1) : normalizedSlashes;

        StringBuilder cleaned = new StringBuilder(baseName.length());
        baseName.codePoints().forEach(cp -> {
            if (cp == 0 || Character.isISOControl(cp) || Character.getType(cp) == Character.FORMAT) {
                return;
            }
            if (cp == '/' || cp == '\\' || cp == ':' || cp == '*' || cp == '?'
                    || cp == '"' || cp == '\'' || cp == '<' || cp == '>' || cp == '|' || cp == ';') {
                cleaned.append('_');
                return;
            }
            if (Character.isWhitespace(cp)) {
                cleaned.append(' ');
                return;
            }
            if (Character.isLetterOrDigit(cp) || cp == '.' || cp == '_' || cp == '-' || cp == '(' || cp == ')') {
                cleaned.appendCodePoint(cp);
            } else {
                cleaned.append('_');
            }
        });

        String collapsed = MULTIPLE_DOTS.matcher(MULTIPLE_SPACES.matcher(cleaned.toString()).replaceAll(" "))
                .replaceAll(".");
        int start = 0;
        int end = collapsed.length();
        while (start < end && (collapsed.charAt(start) == '.' || collapsed.charAt(start) == ' ')) {
            start++;
        }
        while (end > start && (collapsed.charAt(end - 1) == '.' || collapsed.charAt(end - 1) == ' ')) {
            end--;
        }
        String result = collapsed.substring(start, end);
        if (result.isEmpty() || result.chars().allMatch(c -> c == '_')) {
            throw BoardApiException.badRequest("INVALID_FILENAME",
                    "filename must contain at least one valid character.");
        }
        if (result.length() > MAX_SANITIZED_FILENAME_LENGTH) {
            result = truncatePreservingExtension(result, MAX_SANITIZED_FILENAME_LENGTH);
        }
        return result;
    }

    public void validateUploadedBytes(
            String declaredMime,
            byte[] headerBytes,
            long actualByteSize,
            long expectedByteSize,
            long maxFileBytes) {
        if (actualByteSize <= 0 || headerBytes == null || headerBytes.length == 0) {
            throw BoardApiException.badRequest("EMPTY_FILE", "Uploaded file must not be empty.");
        }
        if (actualByteSize > maxFileBytes) {
            throw BoardApiException.payloadTooLarge("FILE_TOO_LARGE",
                    "Uploaded file exceeds the maximum allowed size of " + maxFileBytes + " bytes.");
        }
        if (actualByteSize != expectedByteSize) {
            throw BoardApiException.badRequest("FILE_SIZE_MISMATCH",
                    "Uploaded file size does not match the reserved upload size.");
        }

        String mime = normalizeMime(declaredMime);
        if (mime == null || !ALLOWED_MIMES.contains(mime)) {
            throw BoardApiException.badRequest("UNSUPPORTED_FILE_TYPE",
                    "This file type is not supported for task attachments.");
        }

        if (isExecutableOrActivePayload(headerBytes, TEXT_MIMES.contains(mime))) {
            throw BoardApiException.badRequest("EXECUTABLE_FILE_REJECTED",
                    "Uploaded file matches an executable or active script signature and was rejected.");
        }

        boolean matches = switch (mime) {
            case "image/png" -> startsWith(headerBytes, PNG_MAGIC);
            case "image/jpeg" -> startsWith(headerBytes, JPEG_MAGIC);
            case "image/gif" -> startsWith(headerBytes, GIF87_MAGIC) || startsWith(headerBytes, GIF89_MAGIC);
            case "image/webp" -> isWebp(headerBytes);
            case "application/pdf" -> startsWith(headerBytes, PDF_MAGIC);
            case "application/zip",
                 "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                 "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" -> isZip(headerBytes);
            case "text/plain", "text/csv", "text/markdown" -> isValidUtf8Text(headerBytes, actualByteSize);
            case "application/json" -> isValidUtf8JsonPrefix(headerBytes, actualByteSize);
            default -> false;
        };

        if (!matches) {
            throw BoardApiException.badRequest("MIME_TYPE_MISMATCH",
                    "Uploaded file content does not match its declared content type (" + mime + ").");
        }
    }

    public boolean isSafeRasterImage(String contentType) {
        String normalized = normalizeMime(contentType);
        return normalized != null && SAFE_RASTER_IMAGE_MIMES.contains(normalized);
    }

    /** Builds a safe Content-Disposition header; inline is allowed ONLY for verified safe raster images. */
    public String buildContentDisposition(String sanitizedFilename, String verifiedContentType, boolean inlineRequested) {
        String dispositionType = inlineRequested && isSafeRasterImage(verifiedContentType) ? "inline" : "attachment";
        String safeName = sanitizeFilename(sanitizedFilename);
        String asciiFallback = toAsciiFallbackFilename(safeName);
        String encodedUtf8 = URLEncoder.encode(safeName, StandardCharsets.UTF_8).replace("+", "%20");
        return dispositionType + "; filename=\"" + asciiFallback + "\"; filename*=UTF-8''" + encodedUtf8;
    }

    public static String normalizeMime(String rawContentType) {
        if (rawContentType == null || rawContentType.isBlank()) {
            return null;
        }
        String trimmed = rawContentType.trim();
        int semicolon = trimmed.indexOf(';');
        String base = (semicolon >= 0 ? trimmed.substring(0, semicolon) : trimmed).trim().toLowerCase(Locale.ROOT);
        return base.isEmpty() ? null : base;
    }

    private static boolean isExecutableOrActivePayload(byte[] bytes, boolean textMime) {
        if (startsWith(bytes, MZ_MAGIC) || startsWith(bytes, ELF_MAGIC)) {
            return true;
        }
        for (byte[] macho : MACHO_MAGICS) {
            if (startsWith(bytes, macho)) {
                return true;
            }
        }
        int offset = skipUtf8Bom(bytes);
        if (offset + 1 < bytes.length && bytes[offset] == '#' && bytes[offset + 1] == '!') {
            return true;
        }

        String lowerAsciiPrefix = toLowerAsciiPrefix(bytes, offset);
        String trimmed = lowerAsciiPrefix.stripLeading();
        if (trimmed.startsWith("<!doctype html")
                || trimmed.startsWith("<html")
                || trimmed.startsWith("<script")
                || trimmed.startsWith("<svg")
                || trimmed.startsWith("<iframe")
                || trimmed.startsWith("<object")
                || trimmed.startsWith("<embed")
                || trimmed.startsWith("javascript:")) {
            return true;
        }
        if (trimmed.startsWith("<?xml")
                && (trimmed.contains("<svg") || trimmed.contains("<html") || trimmed.contains("<script"))) {
            return true;
        }
        return textMime && lowerAsciiPrefix.contains("<script");
    }

    private static boolean isWebp(byte[] bytes) {
        return bytes.length >= 12
                && bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F'
                && bytes[8] == 'W' && bytes[9] == 'E' && bytes[10] == 'B' && bytes[11] == 'P';
    }

    private static boolean isZip(byte[] bytes) {
        return startsWith(bytes, ZIP_LOCAL_MAGIC)
                || startsWith(bytes, ZIP_EMPTY_MAGIC)
                || startsWith(bytes, ZIP_SPANNED_MAGIC);
    }

    private static boolean isValidUtf8Text(byte[] bytes, long actualByteSize) {
        for (byte b : bytes) {
            int unsigned = b & 0xFF;
            if (unsigned == 0x00) {
                return false;
            }
            if (unsigned < 0x20 && unsigned != '\t' && unsigned != '\n' && unsigned != '\r' && unsigned != '\f') {
                return false;
            }
        }
        int lengthToCheck = bytes.length;
        if (actualByteSize > bytes.length) {
            // A 4096-byte prefix may slice a multi-byte UTF-8 sequence at the very end; trim up to 3 trailing bytes.
            lengthToCheck = trimTruncatedUtf8Tail(bytes);
        }
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            CharBuffer ignored = decoder.decode(ByteBuffer.wrap(bytes, 0, lengthToCheck));
            return ignored != null;
        } catch (CharacterCodingException e) {
            return false;
        }
    }

    private static boolean isValidUtf8JsonPrefix(byte[] bytes, long actualByteSize) {
        if (!isValidUtf8Text(bytes, actualByteSize)) {
            return false;
        }
        int offset = skipUtf8Bom(bytes);
        while (offset < bytes.length && isJsonWhitespace(bytes[offset])) {
            offset++;
        }
        if (offset >= bytes.length) {
            return false;
        }
        byte b = bytes[offset];
        if (b == '{' || b == '[' || b == '"' || (b >= '0' && b <= '9')) {
            return true;
        }
        if (b == '-') {
            return offset + 1 < bytes.length && bytes[offset + 1] >= '0' && bytes[offset + 1] <= '9';
        }
        return matchesJsonLiteral(bytes, offset, "true")
                || matchesJsonLiteral(bytes, offset, "false")
                || matchesJsonLiteral(bytes, offset, "null");
    }

    private static boolean isJsonWhitespace(byte b) {
        return b == ' ' || b == '\t' || b == '\r' || b == '\n';
    }

    private static boolean matchesJsonLiteral(byte[] bytes, int offset, String literal) {
        int end = offset + literal.length();
        if (end > bytes.length) {
            return false;
        }
        for (int i = 0; i < literal.length(); i++) {
            if (bytes[offset + i] != (byte) literal.charAt(i)) {
                return false;
            }
        }
        return end == bytes.length || isJsonWhitespace(bytes[end]);
    }

    private static int trimTruncatedUtf8Tail(byte[] bytes) {
        int len = bytes.length;
        int continuationCount = 0;
        int idx = len - 1;
        while (idx >= 0 && continuationCount < 3 && (bytes[idx] & 0xC0) == 0x80) {
            continuationCount++;
            idx--;
        }
        if (idx < 0) {
            return len;
        }
        int lead = bytes[idx] & 0xFF;
        int expectedBytes;
        if ((lead & 0x80) == 0) {
            return len;
        } else if ((lead & 0xE0) == 0xC0) {
            expectedBytes = 2;
        } else if ((lead & 0xF0) == 0xE0) {
            expectedBytes = 3;
        } else if ((lead & 0xF8) == 0xF0) {
            expectedBytes = 4;
        } else {
            return len;
        }
        int presentBytes = len - idx;
        return presentBytes < expectedBytes ? idx : len;
    }

    private static int skipUtf8Bom(byte[] bytes) {
        if (bytes.length >= 3
                && (bytes[0] & 0xFF) == 0xEF
                && (bytes[1] & 0xFF) == 0xBB
                && (bytes[2] & 0xFF) == 0xBF) {
            return 3;
        }
        return 0;
    }

    private static String toLowerAsciiPrefix(byte[] bytes, int offset) {
        int len = Math.min(bytes.length - offset, HEADER_INSPECTION_BYTES);
        if (len <= 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder(len);
        for (int i = offset; i < offset + len; i++) {
            int c = bytes[i] & 0xFF;
            if (c >= 'A' && c <= 'Z') {
                sb.append((char) (c + 32));
            } else if (c >= 0x20 && c < 0x7F || c == '\t' || c == '\n' || c == '\r') {
                sb.append((char) c);
            }
        }
        return sb.toString();
    }

    private static boolean startsWith(byte[] data, byte[] prefix) {
        if (data.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if (data[i] != prefix[i]) {
                return false;
            }
        }
        return true;
    }

    private static String extractExtension(String filename) {
        int dot = filename.lastIndexOf('.');
        if (dot <= 0 || dot >= filename.length() - 1) {
            return null;
        }
        return filename.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static String truncatePreservingExtension(String name, int maxLen) {
        int dot = name.lastIndexOf('.');
        if (dot > 0 && name.length() - dot <= 16) {
            String ext = name.substring(dot);
            int stemLimit = Math.max(1, maxLen - ext.length());
            return name.substring(0, stemLimit) + ext;
        }
        return name.substring(0, maxLen);
    }

    private static String toAsciiFallbackFilename(String filename) {
        StringBuilder sb = new StringBuilder(filename.length());
        for (int i = 0; i < filename.length(); i++) {
            char c = filename.charAt(i);
            if (c >= 0x20 && c < 0x7F && c != '"' && c != '\\' && c != ';') {
                sb.append(c);
            } else {
                sb.append('_');
            }
        }
        String fallback = sb.toString().strip();
        return fallback.isEmpty() ? "attachment" : fallback;
    }

    public static Set<String> zipContainerMimes() {
        return ZIP_CONTAINER_MIMES;
    }
}
