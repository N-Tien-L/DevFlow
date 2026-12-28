package io.devflow.split;

import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** The accounts whose access tokens may use MCP in this stack. The default is nobody. */
record McpApproval(boolean everyone, Set<UUID> users) implements Predicate<UUID> {
    static final String SETTING = "MCP_APPROVED_USERS";
    private static final Pattern USER = Pattern.compile("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}");

    /** Reads a comma separated list of user IDs, or {@code *} for every active account. */
    static McpApproval parse(String value) {
        if (value == null || value.isBlank()) {
            return new McpApproval(false, Set.of());
        }
        if ("*".equals(value.strip())) {
            return new McpApproval(true, Set.of());
        }
        var listed = Stream.of(value.split(",", -1)).map(String::strip).toList();
        if (!listed.stream().allMatch(user -> USER.matcher(user).matches())) {
            throw new IllegalStateException(SETTING + " must be empty, * or a comma separated list of user IDs");
        }
        return new McpApproval(false, listed.stream().map(UUID::fromString).collect(Collectors.toUnmodifiableSet()));
    }

    @Override
    public boolean test(UUID user) {
        return everyone || users.contains(user);
    }
}
