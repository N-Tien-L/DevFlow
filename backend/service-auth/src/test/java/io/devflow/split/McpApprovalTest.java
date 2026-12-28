package io.devflow.split;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class McpApprovalTest {
    private static final UUID USER = UUID.randomUUID();
    private static final UUID OTHER = UUID.randomUUID();

    @Test
    void withoutAListNobodyIsApproved() {
        for (String empty : new String[] {null, "", "  "}) {
            assertFalse(McpApproval.parse(empty).test(USER));
        }
    }

    @Test
    void aListApprovesOnlyItsUsersAndAStarApprovesEveryone() {
        var listed = McpApproval.parse(" " + USER + " , " + UUID.randomUUID());
        assertTrue(listed.test(USER));
        assertFalse(listed.test(OTHER));
        assertTrue(McpApproval.parse(" * ").test(OTHER));
    }

    @Test
    void anUnreadableListStopsTheStartWithoutRepeatingItsValue() {
        for (String wrong : List.of("everyone", "1-1-1-1-1", USER + ",", USER + ",*", "**", USER + ";" + OTHER,
                USER + ",someone@example.test")) {
            var refused = assertThrows(IllegalStateException.class, () -> McpApproval.parse(wrong));
            assertTrue(refused.getMessage().contains("MCP_APPROVED_USERS"));
            assertFalse(refused.getMessage().contains(wrong), "the message repeats the value");
        }
    }
}
