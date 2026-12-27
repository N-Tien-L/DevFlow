package io.devflow.split;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.URI;
import java.util.UUID;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;

/** Tells Board which verified viewers watch a board. Board owns the presence state and leases every viewer. */
public final class GatewayPresence implements DisposableBean {
    /** Room for one renewal of every socket, because a restart can bring them all back together. */
    private static final int QUEUE_CAPACITY = 1024;
    private final RealtimeRelay relay;

    GatewayPresence(ObjectProvider<MeterRegistry> meters, Environment env) {
        relay = new RealtimeRelay("gateway",
                URI.create(env.getProperty("devflow.split.presence-url", "http://board:8083/presence")),
                GatewayRelayReceiver.gatewayKey(env), meters.getIfAvailable(SimpleMeterRegistry::new), QUEUE_CAPACITY);
    }

    /** Never blocks. A lost message is repaired by the next renewal or by the end of the lease. */
    public void announce(UUID boardId, RealtimeViewer viewer) {
        relay.publish(RealtimeTarget.presence(boardId).destination(), null, viewer);
    }

    @Override
    public void destroy() {
        relay.close();
    }
}
