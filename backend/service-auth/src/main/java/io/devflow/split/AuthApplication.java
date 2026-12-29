package io.devflow.split;

import io.devflow.split.fixture.AuthBootstrapCli;
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.springframework.beans.factory.config.SingletonBeanRegistry;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader;
import org.springframework.jdbc.core.JdbcTemplate;

public final class AuthApplication {
    public static void main(String[] args) throws Exception {
        if (args.length > 0 && "bootstrap".equals(args[0])) {
            int exitCode = AuthBootstrapCli.run(Arrays.copyOfRange(args, 1, args.length));
            if (exitCode != 0) {
                System.exit(exitCode);
            }
            return;
        }
        Database.launch("auth", 4, args, (data, beans) -> {
            var memberships = new AuthMembershipReads(data);
            if (System.getenv("SPLIT_INTERNAL_SECRET_FILE") != null) {
                var jdbc = new JdbcTemplate(data);
                jdbc.setQueryTimeout(2);
                var approval = McpApproval.parse(System.getenv(McpApproval.SETTING));
                beans.registerSingleton("actorReads",
                        ScopedReads.serve("auth", path -> ownerRead(jdbc, memberships, approval, path)));
            }
            beans.registerSingleton("membershipReads", memberships);
            registerRest(data, beans);
        });
    }

    /** Answers a read that {@link ScopedReads} already checked: the caller, the signature and the arguments. */
    static String ownerRead(JdbcTemplate jdbc, MembershipReads memberships, String[] path) {
        return ownerRead(jdbc, memberships, McpApproval.parse(null), path);
    }

    static String ownerRead(JdbcTemplate jdbc, MembershipReads memberships, McpApproval approval, String[] path) {
        return switch (path[4]) {
            case "mcp-token" -> Boolean.toString(AuthMcpReads.live(jdbc, approval,
                    UUID.fromString(path[5]), UUID.fromString(path[6])));
            case "mcp-workspaces" -> AuthMcpReads.workspaces(jdbc, approval,
                    UUID.fromString(path[5]), UUID.fromString(path[6]));
            case "member-names" -> AuthMcpReads.names(jdbc, approval, memberships, UUID.fromString(path[5]),
                    UUID.fromString(path[6]), UUID.fromString(path[7]),
                    Arrays.stream(path[8].split(",")).map(UUID::fromString).distinct().toList());
            case "member" -> jdbc.queryForObject("""
                    SELECT EXISTS(SELECT 1 FROM workspace_members m JOIN users u ON u.id=m.user_id
                    WHERE m.workspace_id=? AND m.user_id=? AND u.status='ACTIVE')
                    """, Boolean.class, UUID.fromString(path[5]), UUID.fromString(path[6])).toString();
            // One line for each requested user, so that a missing answer is never taken for a "no".
            case "members" -> {
                var users = Arrays.stream(path[6].split(",")).map(UUID::fromString).distinct().toList();
                var members = memberships.members(UUID.fromString(path[5]), users);
                yield users.stream().map(user -> user + ":" + members.contains(user)).collect(Collectors.joining("\n"));
            }
            // For cleanup: a membership exists whether or not the account is active.
            case "known-members" -> {
                var users = Arrays.stream(path[6].split(",")).map(UUID::fromString).distinct().toList();
                var known = Set.copyOf(jdbc.queryForList("""
                        SELECT user_id FROM workspace_members
                        WHERE workspace_id=? AND user_id=ANY(string_to_array(?, ',')::uuid[])
                        """, UUID.class, UUID.fromString(path[5]), path[6]));
                yield users.stream().map(user -> user + ":" + known.contains(user)).collect(Collectors.joining("\n"));
            }
            case "workspace" -> jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM workspaces WHERE id=?)",
                    Boolean.class, UUID.fromString(path[5])).toString();
            case "user" -> jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM users WHERE id=?)",
                    Boolean.class, UUID.fromString(path[5])).toString();
            // Empty when the account may not get email. The address must not be logged or stored by the caller.
            case "email" -> jdbc.queryForList("""
                    SELECT email FROM users WHERE id=? AND status='ACTIVE' AND email_verified_at IS NOT NULL
                    """, String.class, UUID.fromString(path[5])).stream().findFirst().orElse("");
            case "actor" -> jdbc.queryForList("""
                    SELECT user_id::text FROM user_identities WHERE provider='GITHUB' AND provider_user_id=?
                    """, String.class, Long.toString(Long.parseLong(path[5]))).stream().findFirst().orElse("");
            default -> throw new IllegalArgumentException();
        };
    }

    static void registerRest(DataSource data, SingletonBeanRegistry beans) {
        beans.registerSingleton("authDataSource", data);
        new AnnotatedBeanDefinitionReader((BeanDefinitionRegistry) beans).register(AuthOwnerConfiguration.class);
    }
}
