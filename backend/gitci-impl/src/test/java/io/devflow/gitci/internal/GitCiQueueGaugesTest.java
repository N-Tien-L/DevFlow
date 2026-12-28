package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.jdbc.core.JdbcTemplate;

class GitCiQueueGaugesTest {

    @Test
    void readingTheGaugesNeverTouchesTheDatabaseAndAnOutageCostsOneConnectionAttempt() throws Exception {
        var attempts = new AtomicInteger();
        var data = Mockito.mock(DataSource.class);
        Mockito.when(data.getConnection()).thenAnswer(call -> {
            attempts.incrementAndGet();
            throw new SQLException("down");
        });
        var meters = new SimpleMeterRegistry();
        var jdbc = new JdbcTemplate(data);
        jdbc.setLazyInit(true);
        var jobs = new GitCiRetentionJobs(jdbc, new NoOpTransactionManager(), event -> { }, meters,
                Mockito.mock(CiClusterDatabase.class));
        attempts.set(0);

        var gauges = meters.getMeters().stream().filter(Gauge.class::isInstance).map(Gauge.class::cast)
                .filter(gauge -> gauge.getId().getName().contains("outbox")).toList();
        assertThat(gauges).hasSize(7).allSatisfy(gauge -> assertThat(gauge.value()).isNaN());
        assertThat(attempts).hasValue(0);

        jobs.refreshQueueGauges();
        assertThat(attempts).hasValue(1);
        assertThat(gauges).allSatisfy(gauge -> assertThat(gauge.value()).isNaN());
    }

    @Test
    void aRefreshStoresWhatTheDatabaseSays() {
        var meters = new SimpleMeterRegistry();
        var jdbc = Mockito.mock(JdbcTemplate.class);
        Mockito.when(jdbc.queryForObject(Mockito.anyString(), Mockito.eq(Long.class), Mockito.any())).thenReturn(3L);
        Mockito.when(jdbc.queryForObject(Mockito.anyString(), Mockito.eq(Long.class))).thenReturn(4L);
        Mockito.when(jdbc.queryForObject(Mockito.anyString(), Mockito.eq(Double.class))).thenReturn(5d);
        var jobs = new GitCiRetentionJobs(jdbc, new NoOpTransactionManager(), event -> { }, meters,
                Mockito.mock(CiClusterDatabase.class));

        jobs.refreshQueueGauges();

        assertThat(meters.get("devflow.gitci.outbox.depth").tag("status", "FAILED").gauge().value()).isEqualTo(3);
        assertThat(meters.get("devflow.gitci.ci.outbox.depth").gauge().value()).isEqualTo(4);
        assertThat(meters.get("devflow.gitci.outbox.oldest.pending.seconds").gauge().value()).isEqualTo(5);
        assertThat(meters.get("devflow.gitci.ci.outbox.oldest.seconds").gauge().value()).isEqualTo(5);
    }
}
