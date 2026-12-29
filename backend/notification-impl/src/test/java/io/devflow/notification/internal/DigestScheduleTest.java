package io.devflow.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;

class DigestScheduleTest {
    private final ZoneId newYork = ZoneId.of("America/New_York");

    @Test
    void gapUsesFirstValidInstantAndOverlapUsesEarlierOffset() {
        assertThat(DigestSchedule.sendAt(LocalDate.parse("2026-03-08"), LocalTime.of(2, 30), newYork))
                .isEqualTo(Instant.parse("2026-03-08T07:00:00Z"));
        assertThat(DigestSchedule.sendAt(LocalDate.parse("2026-11-01"), LocalTime.of(1, 30), newYork))
                .isEqualTo(Instant.parse("2026-11-01T05:30:00Z"));
    }

    @Test
    void afterDowntimeUsesMostRecentDueDateAndLocalMidnight() {
        var window = DigestSchedule.window(Instant.parse("2026-03-11T09:00:00Z"),
                Instant.parse("2026-03-07T13:00:00Z"), LocalTime.of(8, 0), newYork);
        assertThat(window.date()).isEqualTo(LocalDate.parse("2026-03-10"));
        assertThat(window.cutoff()).isEqualTo(Instant.parse("2026-03-10T04:00:00Z"));
        assertThat(window.scheduledAt()).isEqualTo(Instant.parse("2026-03-10T12:00:00Z"));
    }

    @Test
    void previewBeforeFirstDueTimeUsesUpcomingDate() {
        var window = DigestSchedule.window(Instant.parse("2026-03-11T09:00:00Z"),
                Instant.parse("2026-03-11T12:00:00Z"), LocalTime.of(8, 0), newYork);
        assertThat(window.date()).isEqualTo(LocalDate.parse("2026-03-11"));
        assertThat(window.cutoff()).isEqualTo(Instant.parse("2026-03-11T04:00:00Z"));
    }
}
