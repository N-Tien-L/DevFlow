package io.devflow.gitci.internal;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

record CiClusterSignature(String hash, int version, String exportSignature, String safeLabel) {
    private static final int VERSION = 1;
    private static final int MAX_FRAMES = 5;
    private static final Set<String> GENERIC_CLASSES = Set.of("Error", "Exception", "java.lang.Error", "java.lang.Exception");
    private static final String SYMBOL = "[A-Za-z_$][A-Za-z0-9_.$]{0,159}";
    private static final Pattern ANSI = Pattern.compile("\u001b(?:\\][^\u0007\u001b]*(?:\u0007|\u001b\\\\)|\\[[0-?]*+[ -/]*+[@-~]|[@-_])");
    private static final Pattern PREFIX = Pattern.compile(
            "^(?:\\[?\\d{4}-\\d{2}-\\d{2}[T ]\\d{2}:\\d{2}:\\d{2}(?:\\.\\d{1,12})?(?:Z|[+-]\\d{2}:?\\d{2})?\\]?\\s+)?"
                    + "(?:(?:##\\[error]|::error::)\\s*)?"
                    + "(?:(?:Caused by:|Suppressed:|Exception in thread \"[^\"\\r\\n]{1,100}\")\\s+)?");
    private static final Pattern CLASS = Pattern.compile(
            "^((?:[A-Za-z_$][A-Za-z0-9_$]{0,63}\\.){0,8}(?:[A-Za-z_$][A-Za-z0-9_$]{0,63})?"
                    + "(?:Exception|Error))(?=\\s*:|$)");
    private static final Pattern CODE = Pattern.compile(
            "^(TS\\d{4,5}|CS\\d{4}|E\\d{4}|ENOENT|EACCES|EPERM|ECONNREFUSED|ETIMEDOUT|EADDRINUSE|ENOSPC)(?=\\s|:|$)");
    private static final Pattern JAVA_OR_JS_FRAME = Pattern.compile(
            "^at\\s+(?:[A-Za-z0-9_.@-]{1,80}/)?(" + SYMBOL + "|[A-Za-z0-9_.$]+\\.<init>)"
                    + "\\s*\\([^\\r\\n()]{1,512}\\)\\s*$");
    private static final Pattern PYTHON_FRAME = Pattern.compile(
            "^File \"[^\"\\r\\n]{1,512}\", line \\d{1,10}, in (" + SYMBOL + ")\\s*$");
    private static final Pattern SENSITIVE = Pattern.compile(
            "(?i)(?:github_pat_|gh[pousr]_|sk_|xox[bpars]_|hf_|akia|asia|eyJ[a-z0-9]{8}|[a-f0-9]{12,}|[0-9]{6,}|"
                    + "(?:password|passwd|secret|token|credential|privatekey|apikey)[a-z0-9_$]{8,})");

    // Only send known language/runtime symbols and compiler codes. Application symbols contribute to the local hash.
    private static final Set<String> EXPORT_CLASSES = Set.of(
            "java.lang.AssertionError", "java.lang.IllegalArgumentException", "java.lang.IllegalStateException",
            "java.lang.NullPointerException", "java.lang.ClassCastException", "java.lang.NumberFormatException",
            "java.lang.IndexOutOfBoundsException", "java.lang.ArrayIndexOutOfBoundsException",
            "java.lang.UnsupportedOperationException", "java.io.IOException", "java.io.FileNotFoundException",
            "java.net.ConnectException", "java.net.SocketTimeoutException", "java.sql.SQLException",
            "AssertionError", "AttributeError", "FileNotFoundError", "ImportError", "IndexError", "KeyError",
            "Error", "ModuleNotFoundError", "NameError", "ReferenceError", "RuntimeError", "RangeError",
            "SyntaxError", "TimeoutError", "TypeError", "ValueError", "ZeroDivisionError");
    private static final Set<String> EXPORT_FRAMES = Set.of(
            "java.lang.Thread.run", "java.lang.reflect.Method.invoke", "java.util.Objects.requireNonNull",
            "java.util.ArrayList.get", "java.lang.Integer.parseInt", "java.lang.Long.parseLong",
            "java.util.concurrent.FutureTask.run", "java.util.concurrent.ThreadPoolExecutor.runWorker",
            "java.util.concurrent.ThreadPoolExecutor$Worker.run", "java.net.Socket.connect",
            "java.nio.file.Files.newInputStream", "java.nio.file.Files.readAllBytes");

    static CiClusterSignature extract(String excerpt) {
        if (excerpt == null || excerpt.isBlank()) return null;
        String bounded = excerpt.substring(0, Math.min(excerpt.length(), CiLogSanitizer.MAX_SNIPPET));
        String kind = null;
        String exportKind = null;
        String genericKind = null;
        var frames = new ArrayList<String>(MAX_FRAMES);
        for (String rawLine : ANSI.matcher(bounded).replaceAll("").lines().toList()) {
            String line = PREFIX.matcher(rawLine.strip()).replaceFirst("").strip();
            if (kind == null) {
                var exception = CLASS.matcher(line);
                var code = CODE.matcher(line);
                if (exception.find() && isSafeSymbol(exception.group(1))) {
                    String candidate = exception.group(1);
                    if (GENERIC_CLASSES.contains(candidate)) {
                        if (genericKind == null) genericKind = candidate;
                    } else {
                        kind = candidate;
                        if (EXPORT_CLASSES.contains(kind)) exportKind = kind;
                    }
                } else if (code.find()) {
                    kind = code.group(1);
                    exportKind = kind;
                }
            }
            if (frames.size() < MAX_FRAMES) {
                var frame = JAVA_OR_JS_FRAME.matcher(line);
                if (!frame.matches()) frame = PYTHON_FRAME.matcher(line);
                if (frame.matches() && isSafeSymbol(frame.group(1))) frames.add(frame.group(1));
            }
            if (kind != null && frames.size() == MAX_FRAMES) break;
        }
        if (kind == null && frames.isEmpty()) return null;
        if (kind == null && genericKind != null) {
            kind = genericKind;
            if (EXPORT_CLASSES.contains(kind)) exportKind = kind;
        }
        List<String> exportFrames = frames.stream().filter(EXPORT_FRAMES::contains).toList();
        String export = exportKind == null && (kind != null || exportFrames.isEmpty())
                || exportFrames.size() != frames.size()
                ? null : canonical(exportKind, exportFrames);
        String label = exportKind == null ? "CI failure" : exportKind.substring(exportKind.lastIndexOf('.') + 1);
        return new CiClusterSignature(sha256("v" + VERSION + "\n" + canonical(kind, frames)), VERSION, export, label);
    }

    private static boolean isSafeSymbol(String symbol) {
        return !SENSITIVE.matcher(symbol).find();
    }

    private static String canonical(String kind, List<String> frames) {
        var result = new ArrayList<String>(frames.size() + 1);
        if (kind != null) result.add("error " + kind);
        frames.forEach(frame -> result.add("at " + frame));
        return String.join("\n", result);
    }

    private static String sha256(String canonical) {
        try {
            byte[] fingerprint = MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(fingerprint);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is required by Java", ex);
        }
    }

    @Override
    public String toString() {
        return "CiClusterSignature[version=" + version + "]";
    }
}
