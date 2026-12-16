package io.devflow.notification.internal;

import java.net.InetAddress;
import java.net.UnknownHostException;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * T-063 test-only admission stub for {@code ChatWebhookApiIntegrationTest}.
 *
 * <p>It builds the <strong>real</strong> {@link ChatWebhookUrlValidator} and replaces only the DNS
 * lookup with one fixed public address, so every admission rule (HTTPS, port 443, user-info, fragment,
 * length, traversal, host allow-list) still runs while the suite never performs a real DNS query. The
 * resolver itself is covered by {@code ChatWebhookDnsResolverTest}.
 *
 * <p>Lives in this package because the validator is package-private by design.
 */
@TestConfiguration
public class ChatWebhookTestAdmission {
    /** TEST-NET-free public address stand-in; no connection is ever opened by these tests. */
    private static final byte[] PUBLIC_ADDRESS = {93, (byte) 184, (byte) 216, 34};

    @Bean("chatWebhookTestValidator")
    @Primary
    ChatWebhookUrlValidator chatWebhookTestValidator(NotificationWebhookProperties properties) {
        return new ChatWebhookUrlValidator(properties, ChatWebhookTestAdmission::publicAddress);
    }

    private static InetAddress[] publicAddress(String host) throws UnknownHostException {
        return new InetAddress[] {InetAddress.getByAddress(host, PUBLIC_ADDRESS)};
    }
}
