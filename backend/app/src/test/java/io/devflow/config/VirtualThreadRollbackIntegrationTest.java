package io.devflow.config;

import org.junit.jupiter.api.DisplayName;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;

/**
 * T-050 (design D1, migration plan): {@code SPRING_THREADS_VIRTUAL_ENABLED=false} puts Tomcat back on its pooled
 * platform threads, and every request still sees only its own identity and log context there.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "SPRING_THREADS_VIRTUAL_ENABLED=false")
@AutoConfigureObservability(tracing = false)
@Import(VirtualThreadRequestIntegrationTest.Config.class)
@DisplayName("Rollback: flag off puts request handling back on platform threads, identities stay isolated")
class VirtualThreadRollbackIntegrationTest extends VirtualThreadRequestIntegrationTest {

    @Override
    boolean expectVirtualThreads() {
        return false;
    }
}
