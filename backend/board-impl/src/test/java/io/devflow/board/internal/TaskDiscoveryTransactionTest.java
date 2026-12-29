package io.devflow.board.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** T-055: both discovery reads must page results and count from one MVCC snapshot. */
class TaskDiscoveryTransactionTest {

    @Test
    void discoveryReadsUseARepeatableReadSnapshotWithinTheReadTimeout() throws Exception {
        assertDiscoveryTransaction(TaskDiscoveryService.class.getMethod(
                "search", UUID.class, String.class, int.class, int.class));
        assertDiscoveryTransaction(TaskDiscoveryService.class.getMethod(
                "myTasks", UUID.class, String.class, String.class, String.class, String.class, String.class,
                String.class, String.class, String.class, int.class, int.class));
    }

    private static void assertDiscoveryTransaction(Method method) {
        Transactional transactional = method.getAnnotation(Transactional.class);
        assertThat(transactional).as(method.getName()).isNotNull();
        assertThat(transactional.readOnly()).as(method.getName()).isTrue();
        assertThat(transactional.isolation()).as(method.getName()).isEqualTo(Isolation.REPEATABLE_READ);
        assertThat(transactional.timeout()).as(method.getName()).isEqualTo(4);
    }
}
