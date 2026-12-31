package io.devflow.gitci.internal;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;

final class DraftPrPreviewPayload {
    private static final int MAGIC = 0x44465031;
    private static final int MAX_DIFF_BYTES = 100_000;
    private static final int MAX_FILES = 10;
    private static final int MAX_PATH_BYTES = 4_096;
    private static final int MAX_TOTAL_FILE_BYTES = 1_048_576;
    private static final int MAX_ENCODED_LENGTH = 2_000_000;

    private DraftPrPreviewPayload() {
    }

    static String encode(String diff, Map<String, byte[]> files) {
        try {
            if (diff == null || files == null || files.size() < 1 || files.size() > MAX_FILES) {
                throw invalid();
            }
            byte[] diffBytes = diff.getBytes(StandardCharsets.UTF_8);
            if (diffBytes.length == 0 || diffBytes.length > MAX_DIFF_BYTES) {
                throw invalid();
            }
            TreeMap<String, byte[]> sorted = new TreeMap<>();
            long total = 0;
            for (Map.Entry<String, byte[]> entry : files.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null) {
                    throw invalid();
                }
                byte[] path = entry.getKey().getBytes(StandardCharsets.UTF_8);
                if (path.length == 0 || path.length > MAX_PATH_BYTES) {
                    throw invalid();
                }
                total += entry.getValue().length;
                if (total > MAX_TOTAL_FILE_BYTES) {
                    throw invalid();
                }
                sorted.put(entry.getKey(), entry.getValue().clone());
            }

            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (DataOutputStream output = new DataOutputStream(bytes)) {
                output.writeInt(MAGIC);
                output.writeInt(diffBytes.length);
                output.write(diffBytes);
                output.writeInt(sorted.size());
                for (Map.Entry<String, byte[]> entry : sorted.entrySet()) {
                    byte[] path = entry.getKey().getBytes(StandardCharsets.UTF_8);
                    output.writeInt(path.length);
                    output.write(path);
                    output.writeInt(entry.getValue().length);
                    output.write(entry.getValue());
                }
            }
            return Base64.getEncoder().encodeToString(bytes.toByteArray());
        } catch (IOException impossible) {
            throw invalid();
        }
    }

    static Decoded decode(String encoded) {
        try {
            if (encoded == null || encoded.isEmpty() || encoded.length() > MAX_ENCODED_LENGTH) {
                throw invalid();
            }
            byte[] raw = Base64.getDecoder().decode(encoded);
            try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(raw))) {
                if (input.readInt() != MAGIC) {
                    throw invalid();
                }
                int diffLength = input.readInt();
                if (diffLength < 1 || diffLength > MAX_DIFF_BYTES) {
                    throw invalid();
                }
                byte[] diffBytes = input.readNBytes(diffLength);
                if (diffBytes.length != diffLength) {
                    throw invalid();
                }
                String diff = new String(diffBytes, StandardCharsets.UTF_8);
                int count = input.readInt();
                if (count < 1 || count > MAX_FILES) {
                    throw invalid();
                }
                TreeMap<String, byte[]> files = new TreeMap<>();
                long total = 0;
                for (int i = 0; i < count; i++) {
                    int pathLength = input.readInt();
                    if (pathLength < 1 || pathLength > MAX_PATH_BYTES) {
                        throw invalid();
                    }
                    byte[] pathBytes = input.readNBytes(pathLength);
                    if (pathBytes.length != pathLength) {
                        throw invalid();
                    }
                    String path = new String(pathBytes, StandardCharsets.UTF_8);
                    int fileLength = input.readInt();
                    if (fileLength < 0 || fileLength > MAX_TOTAL_FILE_BYTES) {
                        throw invalid();
                    }
                    total += fileLength;
                    if (total > MAX_TOTAL_FILE_BYTES) {
                        throw invalid();
                    }
                    byte[] content = input.readNBytes(fileLength);
                    if (content.length != fileLength || files.put(path, content) != null) {
                        throw invalid();
                    }
                }
                if (input.read() != -1) {
                    throw invalid();
                }
                return new Decoded(diff, files);
            }
        } catch (IOException | IllegalArgumentException invalid) {
            throw invalid();
        }
    }

    private static IllegalStateException invalid() {
        return new IllegalStateException("Invalid draft preview payload");
    }

    record Decoded(String diff, Map<String, byte[]> files) {
        Decoded {
            if (diff == null || files == null) {
                throw invalid();
            }
            TreeMap<String, byte[]> copy = new TreeMap<>();
            for (Map.Entry<String, byte[]> entry : files.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null) {
                    throw invalid();
                }
                copy.put(entry.getKey(), entry.getValue().clone());
            }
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
