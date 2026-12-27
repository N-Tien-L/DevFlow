package io.devflow.split;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/** Checks answers that hold one {@code id:value} line for each requested ID. */
final class OwnerAnswers {
    /** The owners refuse a longer list. */
    static final int IDS_PER_READ = 100;

    private OwnerAnswers() {}

    static String list(Collection<UUID> ids) {
        return ids.stream().map(UUID::toString).collect(Collectors.joining(","));
    }

    /** Every ID needs exactly one answer. Anything else is a failed read, not a "no". */
    static Map<UUID, String> perId(String answer, Collection<UUID> asked) {
        var open = new HashSet<>(asked);
        var answers = new HashMap<UUID, String>();
        for (String line : answer.lines().toList()) {
            var fields = line.split(":", -1);
            if (fields.length != 2 || !open.remove(uuid(fields[0]))) {
                throw new IllegalStateException("The owner gave an unusable answer");
            }
            answers.put(uuid(fields[0]), fields[1]);
        }
        if (!open.isEmpty()) {
            throw new IllegalStateException("The owner left an ID undecided");
        }
        return answers;
    }

    static boolean decision(String answer) {
        return switch (answer) {
            case "true" -> true;
            case "false" -> false;
            default -> throw new IllegalStateException("The owner gave no clear decision");
        };
    }

    /** {@code UUID.fromString} also accepts shortened IDs, which no owner sends. */
    static UUID uuid(String value) {
        var id = UUID.fromString(value);
        if (!id.toString().equals(value)) {
            throw new IllegalStateException("The owner gave an unusable ID");
        }
        return id;
    }
}
