package io.devflow.split;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import io.devflow.auth.internal.oauth.GitHubOAuthProperties;
import io.devflow.auth.internal.security.RateLimitProperties;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.support.ResourcePropertySource;

/** Split Auth reads its own settings file, so a changed limit or lifetime must reach both runtimes. */
class AuthSettingsParityTest {

    @Test
    void lifetimesRetriesAndBreakersEqualTheMonolith() throws Exception {
        var monolith = monolith();
        var split = split();
        var expected = new TreeMap<String, String>();
        for (var source : monolith.getPropertySources()) {
            if (source instanceof EnumerablePropertySource<?> listed) {
                for (String name : listed.getPropertyNames()) {
                    if (name.matches("devflow\\.(password-reset|workspace|registration\\.email-domain|verification)\\..+")
                            || name.matches("resilience4j\\.(retry|circuitbreaker)\\.instances\\."
                            + "(verificationEmail|passwordResetEmail|invitationEmail|turnstile)\\..+")) {
                        expected.put(name.replace("[0]", ""), monolith.getProperty(name));
                    }
                }
            }
        }
        assertFalse(expected.isEmpty());
        expected.forEach((name, value) -> assertEquals(value, split.getProperty(name), name));
    }

    @Test
    void routeLimitsEqualTheMonolith() throws Exception {
        var configured = Binder.get(monolith()).bind("devflow.rate-limit", RateLimitProperties.class).get()
                .getPolicies();
        // The split keeps the Java defaults, changed by whatever its own settings file says.
        var defaults = new RateLimitProperties();
        Binder.get(split()).bind("devflow.rate-limit", Bindable.ofInstance(defaults));
        Map<String, RateLimitProperties.Policy> split = defaults.getPolicies();
        for (String name : new String[]{"register", "verify-email", "resend-verification",
                "resend-verification-per-email", "forgot-password", "forgot-password-per-email", "reset-password",
                "workspace-create", "workspace-invite", "workspace-invitation-manage", "invitation-accept",
                "invitation-preview", "pat-create", "pat-manage", "oauth-start", "oauth-callback", "oauth-exchange"}) {
            assertNotNull(configured.get(name), name);
            assertEquals(configured.get(name).getCapacity(), split.get(name).getCapacity(), name);
            assertEquals(configured.get(name).getPeriod(), split.get(name).getPeriod(), name);
        }
    }

    @Test
    void gitHubIsOffByDefaultAndItsLifetimesEqualTheMonolith() throws Exception {
        var expected = Binder.get(monolith()).bind("devflow.oauth.github", GitHubOAuthProperties.class).get();
        var actual = Binder.get(split()).bind("devflow.oauth.github", GitHubOAuthProperties.class).get();
        assertFalse(actual.isEnabled());
        assertFalse(actual.isRestrictedPrebindingOnly());
        assertEquals(expected.isRestrictedPrebindingOnly(), actual.isRestrictedPrebindingOnly());
        assertEquals(expected.isSecureCookie(), actual.isSecureCookie());
        assertEquals(expected.getFlowTtl(), actual.getFlowTtl());
        assertEquals(expected.getHandoffTtl(), actual.getHandoffTtl());
        assertEquals(expected.getReauthTtl(), actual.getReauthTtl());
        assertEquals(expected.getConnectTimeout(), actual.getConnectTimeout());
        assertEquals(expected.getReadTimeout(), actual.getReadTimeout());
    }

    private static StandardEnvironment split() throws Exception {
        var environment = new StandardEnvironment();
        environment.getPropertySources()
                .addFirst(new ResourcePropertySource(new ClassPathResource("split-auth.properties")));
        return environment;
    }

    private static StandardEnvironment monolith() throws Exception {
        var environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new YamlPropertySourceLoader()
                .load("monolith", new FileSystemResource("../app/src/main/resources/application.yml")).getFirst());
        return environment;
    }
}
