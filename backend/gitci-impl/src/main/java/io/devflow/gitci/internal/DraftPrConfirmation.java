package io.devflow.gitci.internal;

import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;

final class DraftPrConfirmation {
    private DraftPrConfirmation() {
    }

    record Base(String ref, String sha, String treeSha) {
        @Override
        public String toString() {
            return "Draft PR base";
        }
    }

    record Reviewed(String diff, Map<String, byte[]> files) {
        Reviewed {
            if (diff == null || files == null) {
                throw new IllegalArgumentException("Invalid reviewed draft");
            }
            TreeMap<String, byte[]> copy = new TreeMap<>();
            for (Map.Entry<String, byte[]> entry : files.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null) {
                    throw new IllegalArgumentException("Invalid reviewed draft");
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

        @Override
        public String toString() {
            return "Reviewed draft payload";
        }
    }

    sealed interface Result permits Confirmed, Duplicate {
    }

    record Confirmed(DraftPrAdmission.Request request, DraftPrAdmission.Admitted admitted,
                     DraftPrOperation.Status operation, Base base, Reviewed reviewed)
            implements Result {
        @Override
        public String toString() {
            return "Draft PR confirmation";
        }
    }

    record Duplicate(DraftPrOperation.Status status) implements Result {
        @Override
        public String toString() {
            return "Draft PR duplicate confirmation";
        }
    }
}
