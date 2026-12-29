package io.devflow.split;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

class GatewayRelayReceiverTest {
    @TempDir Path temp;

    @Test
    void listensOnThePrivatePortOnlyAtAGatewayThatHoldsTheKey() throws Exception {
        String key = Files.writeString(temp.resolve("key"), UUID.randomUUID().toString()).toString();
        assertThat(connectors(Map.of("server.port", "8080", "devflow.split.internal-secret-file", key)))
                .containsExactly(8083);
        assertThat(connectors(Map.of("server.port", "0", "devflow.split.internal-secret-file", key)))
                .containsExactly(0);
        assertThat(connectors(Map.of("devflow.split.owner", "board", "devflow.split.internal-secret-file", key)))
                .isEmpty();
        assertThat(connectors(Map.of("devflow.split.internal-secret-file", "")))
                .isEmpty();
    }

    private static java.util.List<Integer> connectors(Map<String, Object> properties) {
        var env = new StandardEnvironment();
        env.getPropertySources().addFirst(new MapPropertySource("test", properties));
        var factory = new TomcatServletWebServerFactory();
        new GatewayRelayReceiver(null, env).customize(factory);
        return factory.getAdditionalTomcatConnectors().stream().map(connector -> connector.getPort()).toList();
    }
}
