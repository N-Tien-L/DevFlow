package io.devflow.gitci.internal;

import static io.devflow.ai.api.DraftPrSuggestion.MAX_DIFF_BYTES;
import static io.devflow.ai.api.DraftPrSuggestion.MAX_FILES;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class DraftPrPatch {
    private static final String INVALID = "Invalid patch";
    private static final int MAX_HUNKS = 10_000;
    static final int MAX_FILE_BYTES = 524_288;
    private static final int MAX_TOTAL_BYTES = 1_048_576;
    private static final Pattern HUNK_HEADER = Pattern.compile(
            "^@@ -(\\d+)(?:,(\\d+))? \\+(\\d+)(?:,(\\d+))? @@(?: .*)?$");
    private static final String NO_NEWLINE = "\\ No newline at end of file";

    private final List<String> paths;
    private final List<FilePatch> filePatches;
    private final String canonicalDiff;

    private DraftPrPatch(List<String> paths, List<FilePatch> filePatches, String canonicalDiff) {
        this.paths = List.copyOf(paths);
        this.filePatches = List.copyOf(filePatches);
        this.canonicalDiff = canonicalDiff;
    }

    static DraftPrPatch parse(String unifiedDiff) {
        try {
            return doParse(unifiedDiff);
        } catch (RuntimeException e) {
            if (e instanceof IllegalArgumentException && INVALID.equals(e.getMessage())) {
                throw e;
            }
            throw invalid();
        }
    }

    List<String> paths() {
        return paths;
    }

    Result apply(Map<String, byte[]> baseFiles) {
        try {
            return doApply(baseFiles);
        } catch (RuntimeException e) {
            if (e instanceof IllegalArgumentException && INVALID.equals(e.getMessage())) {
                throw e;
            }
            throw invalid();
        }
    }

    private static DraftPrPatch doParse(String unifiedDiff) {
        if (unifiedDiff == null || unifiedDiff.isEmpty() || unifiedDiff.indexOf('\0') >= 0) {
            throw invalid();
        }
        byte[] raw = encodeUtf8(unifiedDiff);
        if (raw.length > MAX_DIFF_BYTES) {
            throw invalid();
        }
        List<String> lines = splitPatchLines(unifiedDiff);
        String canonical = String.join("\n", lines) + "\n";
        if (encodeUtf8(canonical).length > MAX_DIFF_BYTES) {
            throw invalid();
        }

        List<FilePatch> patches = new ArrayList<>();
        int[] index = {0};
        int hunkTotal = 0;
        while (index[0] < lines.size()) {
            if (patches.size() >= MAX_FILES) {
                throw invalid();
            }
            String gitPath = null;
            String line = lines.get(index[0]);
            if (line.startsWith("diff --git ")) {
                gitPath = parseGitLine(line);
                index[0]++;
                if (index[0] < lines.size() && lines.get(index[0]).startsWith("index ")) {
                    validateIndex(lines.get(index[0]));
                    index[0]++;
                }
            } else if (!line.startsWith("--- ")) {
                throw invalid();
            }
            if (index[0] + 1 >= lines.size()) {
                throw invalid();
            }
            String oldHeader = lines.get(index[0]++);
            String newHeader = lines.get(index[0]++);
            if (!oldHeader.startsWith("--- a/") || !newHeader.startsWith("+++ b/")) {
                throw invalid();
            }
            String oldPath = validatePath(oldHeader.substring(6));
            String newPath = validatePath(newHeader.substring(6));
            if (!oldPath.equals(newPath) || (gitPath != null && !gitPath.equals(oldPath))) {
                throw invalid();
            }

            List<Hunk> hunks = new ArrayList<>();
            while (index[0] < lines.size() && lines.get(index[0]).startsWith("@@")) {
                if (++hunkTotal > MAX_HUNKS) {
                    throw invalid();
                }
                hunks.add(parseHunk(lines, index, hunks));
            }
            if (hunks.isEmpty()) {
                throw invalid();
            }
            patches.add(new FilePatch(oldPath, List.copyOf(hunks)));
        }
        if (patches.isEmpty()) {
            throw invalid();
        }

        List<String> paths = new ArrayList<>();
        for (FilePatch patch : patches) {
            paths.add(patch.path);
        }
        validatePathSet(paths);
        Collections.sort(paths);
        return new DraftPrPatch(paths, patches, canonical);
    }

    private static String parseGitLine(String line) {
        String rest = line.substring("diff --git a/".length());
        if (!line.startsWith("diff --git a/")) {
            throw invalid();
        }
        int search = 0;
        while (true) {
            int at = rest.indexOf(" b/", search);
            if (at < 0) {
                throw invalid();
            }
            String left = rest.substring(0, at);
            String right = rest.substring(at + 3);
            if (!left.isEmpty() && left.equals(right)) {
                return validatePath(left);
            }
            search = at + 1;
        }
    }

    private static void validateIndex(String line) {
        String rest = line.substring("index ".length());
        String[] parts = rest.split(" ", -1);
        if (parts.length < 1 || parts.length > 2) {
            throw invalid();
        }
        String[] hashes = parts[0].split("\\.\\.", -1);
        if (hashes.length != 2 || !isHash(hashes[0]) || !isHash(hashes[1])) {
            throw invalid();
        }
        if (parts.length == 2 && !isRegularMode(parts[1])) {
            throw invalid();
        }
    }

    private static boolean isHash(String value) {
        if (value.length() < 4 || value.length() > 64) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean digit = c >= '0' && c <= '9';
            boolean lower = c >= 'a' && c <= 'f';
            boolean upper = c >= 'A' && c <= 'F';
            if (!digit && !lower && !upper) {
                return false;
            }
        }
        return true;
    }

    private static boolean isRegularMode(String mode) {
        return "100644".equals(mode) || "100755".equals(mode);
    }

    private static Hunk parseHunk(List<String> lines, int[] index, List<Hunk> previous) {
        String header = lines.get(index[0]++);
        if (header.indexOf('\r') >= 0) {
            throw invalid();
        }
        Matcher matcher = HUNK_HEADER.matcher(header);
        if (!matcher.matches()) {
            throw invalid();
        }
        int oldStart = parseHeaderNumber(matcher.group(1));
        int oldCount = matcher.group(2) == null ? 1 : parseHeaderCount(matcher.group(2));
        int newStart = parseHeaderNumber(matcher.group(3));
        int newCount = matcher.group(4) == null ? 1 : parseHeaderCount(matcher.group(4));
        if (oldCount + newCount == 0 || oldCount > MAX_DIFF_BYTES || newCount > MAX_DIFF_BYTES) {
            throw invalid();
        }

        List<DiffLine> oldLines = new ArrayList<>(oldCount);
        List<DiffLine> newLines = new ArrayList<>(newCount);
        int oldSeen = 0;
        int newSeen = 0;
        boolean changed = false;
        while (oldSeen < oldCount || newSeen < newCount) {
            if (index[0] >= lines.size()) {
                throw invalid();
            }
            String body = lines.get(index[0]++);
            if (body.isEmpty()) {
                throw invalid();
            }
            char kind = body.charAt(0);
            String text = body.substring(1);
            DiffLine oldLine = null;
            DiffLine newLine = null;
            if (kind == ' ') {
                if (oldSeen >= oldCount || newSeen >= newCount) {
                    throw invalid();
                }
                oldLine = new DiffLine(text, true);
                newLine = new DiffLine(text, true);
                oldLines.add(oldLine);
                newLines.add(newLine);
                oldSeen++;
                newSeen++;
            } else if (kind == '-') {
                if (oldSeen >= oldCount) {
                    throw invalid();
                }
                oldLine = new DiffLine(text, true);
                oldLines.add(oldLine);
                oldSeen++;
                changed = true;
            } else if (kind == '+') {
                if (newSeen >= newCount) {
                    throw invalid();
                }
                newLine = new DiffLine(text, true);
                newLines.add(newLine);
                newSeen++;
                changed = true;
            } else {
                throw invalid();
            }

            if (index[0] < lines.size() && NO_NEWLINE.equals(lines.get(index[0]))) {
                index[0]++;
                if (oldLine != null) {
                    oldLine.newline = false;
                }
                if (newLine != null) {
                    newLine.newline = false;
                }
            }
        }
        if (oldSeen != oldCount || newSeen != newCount || !changed) {
            throw invalid();
        }
        validateNoNewlinePositions(oldLines);
        validateNoNewlinePositions(newLines);

        if ((oldCount > 0 && oldStart <= 0) || oldStart < 0
                || (newCount > 0 && newStart <= 0) || newStart < 0) {
            throw invalid();
        }
        long oldBoundaryLong = oldCount == 0 ? oldStart : oldStart - 1L;
        long newBoundaryLong = newCount == 0 ? newStart : newStart - 1L;
        if (oldBoundaryLong < 0 || newBoundaryLong < 0
                || oldBoundaryLong > Integer.MAX_VALUE || newBoundaryLong > Integer.MAX_VALUE) {
            throw invalid();
        }
        int oldBoundary = (int) oldBoundaryLong;
        int newBoundary = (int) newBoundaryLong;

        long delta = 0;
        int previousEnd = 0;
        boolean previousWasInsertion = false;
        if (!previous.isEmpty()) {
            Hunk last = previous.get(previous.size() - 1);
            for (Hunk hunk : previous) {
                delta += hunk.newLines.size() - hunk.oldLines.size();
            }
            previousEnd = last.oldBoundary + last.oldLines.size();
            previousWasInsertion = last.oldLines.isEmpty();
        }
        if (oldBoundary < previousEnd
                || (oldBoundary == previousEnd && previousWasInsertion && oldCount == 0)) {
            throw invalid();
        }
        if ((long) oldBoundary + delta != newBoundary) {
            throw invalid();
        }
        return new Hunk(oldBoundary, List.copyOf(oldLines), List.copyOf(newLines));
    }

    private static int parseHeaderNumber(String value) {
        try {
            long parsed = Long.parseLong(value);
            if (parsed < 0 || parsed > Integer.MAX_VALUE) {
                throw invalid();
            }
            return (int) parsed;
        } catch (NumberFormatException e) {
            throw invalid();
        }
    }

    private static int parseHeaderCount(String value) {
        int count = parseHeaderNumber(value);
        if (count > MAX_DIFF_BYTES) {
            throw invalid();
        }
        return count;
    }

    private static void validateNoNewlinePositions(List<DiffLine> lines) {
        for (int i = 0; i + 1 < lines.size(); i++) {
            if (!lines.get(i).newline) {
                throw invalid();
            }
        }
    }

    static String validatePath(String path) {
        if (path == null || path.isEmpty() || path.length() > 4096 || path.charAt(0) == '/' || path.charAt(path.length() - 1) == '/'
                || path.indexOf('\\') >= 0 || path.indexOf(':') >= 0) {
            throw invalid();
        }
        String[] segments = path.split("/", -1);
        for (String segment : segments) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) {
                throw invalid();
            }
            for (int i = 0; i < segment.length(); i++) {
                if (Character.isISOControl(segment.charAt(i))) {
                    throw invalid();
                }
            }
            String lower = segment.toLowerCase(Locale.ROOT);
            if (".git".equals(lower) || ".github".equals(lower) || ".gitmodules".equals(lower)) {
                throw invalid();
            }
        }
        return path;
    }

    static void validatePathSet(Collection<String> paths) {
        Set<String> lowerPaths = new HashSet<>();
        for (String path : paths) {
            String lower = path.toLowerCase(Locale.ROOT);
            if (!lowerPaths.add(lower)) {
                throw invalid();
            }
        }
        for (String current : lowerPaths) {
            int slash = current.indexOf('/');
            while (slash >= 0) {
                if (lowerPaths.contains(current.substring(0, slash))) {
                    throw invalid();
                }
                slash = current.indexOf('/', slash + 1);
            }
        }
    }

    static void validateFileBounds(Map<String, byte[]> files) {
        long total = 0;
        for (byte[] content : files.values()) {
            if (content == null || content.length > MAX_FILE_BYTES) {
                throw invalid();
            }
            total += content.length;
            if (total > MAX_TOTAL_BYTES) {
                throw invalid();
            }
        }
    }

    private Result doApply(Map<String, byte[]> baseFiles) {
        if (baseFiles == null) {
            throw invalid();
        }
        TreeMap<String, byte[]> outputs = new TreeMap<>();
        long beforeTotal = 0;
        long afterTotal = 0;
        int changedFiles = 0;
        Map<String, FilePatch> byPath = new TreeMap<>();
        for (FilePatch filePatch : filePatches) {
            byPath.put(filePatch.path, filePatch);
        }

        for (String path : paths) {
            FilePatch filePatch = byPath.get(path);
            byte[] original = baseFiles.get(path);
            if (filePatch == null || original == null) {
                throw invalid();
            }
            original = original.clone();
            beforeTotal += original.length;
            if (beforeTotal > MAX_TOTAL_BYTES) {
                throw invalid();
            }
            String baseText = decodeUtf8(original);
            if (baseText.indexOf('\0') >= 0) {
                throw invalid();
            }
            List<DiffLine> baseLines = splitFileLines(baseText);
            List<DiffLine> outputLines = new ArrayList<>();
            int cursor = 0;
            for (Hunk hunk : filePatch.hunks) {
                int start = hunk.oldBoundary;
                int end = start + hunk.oldLines.size();
                if (start < cursor || start > baseLines.size() || end > baseLines.size()) {
                    throw invalid();
                }
                for (int i = cursor; i < start; i++) {
                    outputLines.add(baseLines.get(i));
                }
                for (int i = 0; i < hunk.oldLines.size(); i++) {
                    DiffLine expected = hunk.oldLines.get(i);
                    DiffLine actual = baseLines.get(start + i);
                    if (expected.newline != actual.newline || !expected.text.equals(actual.text)) {
                        throw invalid();
                    }
                }
                outputLines.addAll(hunk.newLines);
                cursor = end;
            }
            for (int i = cursor; i < baseLines.size(); i++) {
                outputLines.add(baseLines.get(i));
            }
            String outputText = buildText(outputLines);
            byte[] output = encodeUtf8(outputText);
            if (output.length > MAX_FILE_BYTES) {
                throw invalid();
            }
            afterTotal += output.length;
            if (afterTotal > MAX_TOTAL_BYTES) {
                throw invalid();
            }
            if (!Arrays.equals(original, output)) {
                changedFiles++;
            }
            outputs.put(path, output);
        }
        if (changedFiles == 0) {
            throw invalid();
        }

        String digest = digest(canonicalDiff, paths, outputs);
        return new Result(canonicalDiff, outputs, digest);
    }

    private static List<DiffLine> splitFileLines(String text) {
        if (text.isEmpty()) {
            return new ArrayList<>();
        }
        List<DiffLine> lines = new ArrayList<>();
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                lines.add(new DiffLine(text.substring(start, i), true));
                start = i + 1;
            }
        }
        if (start < text.length()) {
            lines.add(new DiffLine(text.substring(start), false));
        }
        return lines;
    }

    private static String buildText(List<DiffLine> lines) {
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            DiffLine line = lines.get(i);
            boolean last = i + 1 == lines.size();
            if (!last && !line.newline) {
                throw invalid();
            }
            result.append(line.text);
            if (!last || line.newline) {
                result.append('\n');
            }
        }
        return result.toString();
    }

    private static List<String> splitPatchLines(String text) {
        List<String> lines = new ArrayList<>();
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                lines.add(text.substring(start, i));
                start = i + 1;
            }
        }
        if (start < text.length()) {
            lines.add(text.substring(start));
        }
        return lines;
    }

    private static String decodeUtf8(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException e) {
            throw invalid();
        }
    }

    private static byte[] encodeUtf8(String text) {
        try {
            ByteBuffer buffer = StandardCharsets.UTF_8.newEncoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .encode(CharBuffer.wrap(text));
            byte[] bytes = new byte[buffer.remaining()];
            buffer.get(bytes);
            return bytes;
        } catch (CharacterCodingException e) {
            throw invalid();
        }
    }

    private static String digest(String canonicalDiff, List<String> paths,
            Map<String, byte[]> files) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] diffBytes = encodeUtf8(canonicalDiff);
            updateLong(digest, diffBytes.length);
            digest.update(diffBytes);
            updateLong(digest, paths.size());
            for (String path : paths) {
                byte[] pathBytes = encodeUtf8(path);
                updateLong(digest, pathBytes.length);
                digest.update(pathBytes);
                byte[] fileBytes = files.get(path);
                if (fileBytes == null) {
                    throw invalid();
                }
                updateLong(digest, fileBytes.length);
                digest.update(fileBytes);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw invalid();
        }
    }

    private static void updateLong(MessageDigest digest, long value) {
        digest.update(ByteBuffer.allocate(Long.BYTES).putLong(value).array());
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException(INVALID);
    }

    private static final class DiffLine {
        private final String text;
        private boolean newline;

        private DiffLine(String text, boolean newline) {
            this.text = text;
            this.newline = newline;
        }
    }

    private static final class Hunk {
        private final int oldBoundary;
        private final List<DiffLine> oldLines;
        private final List<DiffLine> newLines;

        private Hunk(int oldBoundary, List<DiffLine> oldLines, List<DiffLine> newLines) {
            this.oldBoundary = oldBoundary;
            this.oldLines = oldLines;
            this.newLines = newLines;
        }
    }

    private static final class FilePatch {
        private final String path;
        private final List<Hunk> hunks;

        private FilePatch(String path, List<Hunk> hunks) {
            this.path = path;
            this.hunks = hunks;
        }
    }

    record Result(String diff, Map<String, byte[]> files, String digest) {
        Result {
            if (diff == null || files == null || digest == null) {
                throw invalid();
            }
            TreeMap<String, byte[]> copy = new TreeMap<>();
            for (Map.Entry<String, byte[]> entry : files.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null) {
                    throw invalid();
                }
                copy.put(entry.getKey(), entry.getValue().clone());
            }
            validateFileBounds(copy);
            files = Collections.unmodifiableMap(copy);
        }

        @Override
        public Map<String, byte[]> files() {
            TreeMap<String, byte[]> copy = new TreeMap<>();
            for (Map.Entry<String, byte[]> entry : files.entrySet()) {
                copy.put(entry.getKey(), entry.getValue().clone());
            }
            return Collections.unmodifiableMap(copy);
        }
    }
}
