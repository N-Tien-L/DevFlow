package io.devflow.split;

import io.devflow.split.fixture.AuthBootstrapCli;
import java.util.Arrays;
import javax.sql.DataSource;
import org.springframework.beans.factory.config.SingletonBeanRegistry;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader;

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
            if (System.getenv("SPLIT_INTERNAL_SECRET_FILE") != null) {
                var jdbc = new org.springframework.jdbc.core.JdbcTemplate(data);
                jdbc.setQueryTimeout(2);
                beans.registerSingleton("actorReads", ScopedReads.serve("auth", p -> switch (p[4]) {
                    case "member" -> jdbc.queryForObject("""
                            SELECT EXISTS(SELECT 1 FROM workspace_members m JOIN users u ON u.id=m.user_id
                            WHERE m.workspace_id=? AND m.user_id=? AND u.status='ACTIVE')
                            """, Boolean.class, java.util.UUID.fromString(p[5]), java.util.UUID.fromString(p[6])).toString();
                    case "actor" -> jdbc.queryForList("""
                            SELECT user_id::text FROM user_identities WHERE provider='GITHUB' AND provider_user_id=?
                            """, String.class, Long.toString(Long.parseLong(p[5]))).stream().findFirst().orElse("");
                    default -> throw new IllegalArgumentException();
                }));
            }
            beans.registerSingleton("membershipReads", new AuthMembershipReads(data));
            registerRest(data, beans);
        });
    }

    static void registerRest(DataSource data, SingletonBeanRegistry beans) {
        beans.registerSingleton(Management.OWNER_REST_ROUTES, true);
        beans.registerSingleton("authDataSource", data);
        new AnnotatedBeanDefinitionReader((BeanDefinitionRegistry) beans).register(AuthOwnerConfiguration.class);
    }
}
