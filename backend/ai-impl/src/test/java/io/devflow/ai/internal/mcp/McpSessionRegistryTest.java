package io.devflow.ai.internal.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class McpSessionRegistryTest {

    private final MutableClock clock = new MutableClock();
    private final McpSessionRegistry registry =
            new McpSessionRegistry(3, 2, Duration.ofHours(1), new SimpleMeterRegistry(), clock);
    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();

    @Test
    void aUserOverTheirCapLosesOnlyTheirOwnOldestSession() {
        registry.register("b1", bob);
        registry.register("a1", alice);
        registry.register("a2", alice);
        registry.register("a3", alice);

        assertThat(registry.ownerOf("a1")).isEmpty();
        assertThat(registry.ownerOf("a2")).contains(alice);
        assertThat(registry.ownerOf("a3")).contains(alice);
        assertThat(registry.ownerOf("b1")).contains(bob);
    }

    @Test
    void whenFullNewStreamsAreRefusedInsteadOfEvictingOthers() {
        registry.register("a1", alice);
        registry.register("a2", alice);
        registry.register("b1", bob);

        assertThat(registry.hasCapacity()).isFalse();
        assertThat(registry.ownerOf("b1")).contains(bob);
    }

    @Test
    void idleBindingsExpireButMessagesKeepThemAlive() {
        registry.register("a1", alice);
        registry.register("b1", bob);

        clock.advance(Duration.ofMinutes(50));
        assertThat(registry.ownerOf("a1")).contains(alice);
        clock.advance(Duration.ofMinutes(20));

        assertThat(registry.ownerOf("a1")).contains(alice);
        assertThat(registry.ownerOf("b1")).isEmpty();
        assertThat(registry.size()).isEqualTo(1);
    }

    @Test
    void lookingAtABindingDoesNotKeepItAlive() {
        registry.register("a1", alice);

        clock.advance(Duration.ofMinutes(50));
        assertThat(registry.isBound("a1")).isTrue();
        clock.advance(Duration.ofMinutes(20));

        assertThat(registry.isBound("a1")).isFalse();
        assertThat(registry.isBound("unknown")).isFalse();
    }

    @Test
    void capacityIsRecoveredFromIdleBindings() {
        registry.register("a1", alice);
        registry.register("a2", alice);
        registry.register("b1", bob);
        clock.advance(Duration.ofHours(2));

        assertThat(registry.hasCapacity()).isTrue();
        assertThat(registry.size()).isZero();
    }

    @Test
    void removeForgetsTheBinding() {
        registry.register("a1", alice);

        registry.remove("a1");

        assertThat(registry.ownerOf("a1")).isEmpty();
        assertThat(registry.size()).isZero();
    }

    private static final class MutableClock extends Clock {

        private Instant now = Instant.parse("2026-11-30T00:00:00Z");

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }
    }
}
