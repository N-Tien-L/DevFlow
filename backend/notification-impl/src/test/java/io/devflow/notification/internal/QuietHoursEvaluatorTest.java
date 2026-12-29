package io.devflow.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;

import io.devflow.common.event.EventTypes;
import io.devflow.common.event.RiskDeadlineFlaggedEvent.Severity;
import io.devflow.notification.api.NotificationPreferences.Category;
import io.devflow.notification.internal.NotificationPreferenceStore.PushSettings;
import io.devflow.notification.internal.QuietHoursEvaluator.Decision;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;

class QuietHoursEvaluatorTest {

    private static final ZoneId HCM = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final ZoneId UTC = ZoneId.of("UTC");

    @Test
    void overnightWindowRespectsUserTimezoneBoundaries() {
        // 2026-12-20T16:30:00Z == 2026-12-20 23:30 Asia/Ho_Chi_Minh (inside 22:00-07:00).
        PushSettings hcm = new PushSettings(HCM, true, true, LocalTime.of(22, 0), LocalTime.of(7, 0), true, null);
        PushSettings utc = new PushSettings(UTC, true, true, LocalTime.of(22, 0), LocalTime.of(7, 0), true, null);
        Instant instant = Instant.parse("2026-12-20T16:30:00Z");

        assertThat(QuietHoursEvaluator.evaluate(hcm, instant, Category.COMMENT, EventTypes.TASK_COMMENTED, null))
                .isEqualTo(Decision.SUPPRESS_QUIET_HOURS);
        assertThat(QuietHoursEvaluator.evaluate(utc, instant, Category.COMMENT, EventTypes.TASK_COMMENTED, null))
                .isEqualTo(Decision.DELIVER);

        // Exact window start (22:00 local) is inclusive; exact window end (07:00 local) is exclusive.
        assertThat(QuietHoursEvaluator.isInQuietHours(LocalTime.of(22, 0), LocalTime.of(22, 0), LocalTime.of(7, 0)))
                .isTrue();
        assertThat(QuietHoursEvaluator.isInQuietHours(LocalTime.of(6, 59), LocalTime.of(22, 0), LocalTime.of(7, 0)))
                .isTrue();
        assertThat(QuietHoursEvaluator.isInQuietHours(LocalTime.of(7, 0), LocalTime.of(22, 0), LocalTime.of(7, 0)))
                .isFalse();
        assertThat(QuietHoursEvaluator.isInQuietHours(LocalTime.of(21, 59), LocalTime.of(22, 0), LocalTime.of(7, 0)))
                .isFalse();
    }

    @Test
    void daytimeWindowSuppressesOnlyInsideHalfOpenRange() {
        PushSettings settings = new PushSettings(UTC, true, true, LocalTime.of(9, 0), LocalTime.of(17, 0), true, null);

        assertThat(QuietHoursEvaluator.evaluate(settings, Instant.parse("2026-12-20T08:59:59Z"),
                Category.MENTION, "task.comment_mentioned", null)).isEqualTo(Decision.DELIVER);
        assertThat(QuietHoursEvaluator.evaluate(settings, Instant.parse("2026-12-20T09:00:00Z"),
                Category.MENTION, "task.comment_mentioned", null)).isEqualTo(Decision.SUPPRESS_QUIET_HOURS);
        assertThat(QuietHoursEvaluator.evaluate(settings, Instant.parse("2026-12-20T16:59:59Z"),
                Category.MENTION, "task.comment_mentioned", null)).isEqualTo(Decision.SUPPRESS_QUIET_HOURS);
        assertThat(QuietHoursEvaluator.evaluate(settings, Instant.parse("2026-12-20T17:00:00Z"),
                Category.MENTION, "task.comment_mentioned", null)).isEqualTo(Decision.DELIVER);
    }

    @Test
    void criticalBypassAllowsOnlyCiTaskFailedAndHighDeadlineRiskWhenEnabled() {
        Instant insideQuiet = Instant.parse("2026-12-20T16:30:00Z"); // 23:30 Asia/Ho_Chi_Minh
        PushSettings bypassOn = new PushSettings(HCM, true, true, LocalTime.of(22, 0), LocalTime.of(7, 0), true, null);
        PushSettings bypassOff = new PushSettings(HCM, true, true, LocalTime.of(22, 0), LocalTime.of(7, 0), false, null);

        assertThat(QuietHoursEvaluator.evaluate(bypassOn, insideQuiet, Category.CI_FAILURE, EventTypes.CI_TASK_FAILED, null))
                .isEqualTo(Decision.DELIVER_CRITICAL_BYPASS);
        assertThat(QuietHoursEvaluator.evaluate(bypassOn, insideQuiet, Category.DEADLINE_RISK,
                EventTypes.RISK_DEADLINE_FLAGGED, Severity.HIGH)).isEqualTo(Decision.DELIVER_CRITICAL_BYPASS);

        // Summarized CI failure, MEDIUM/LOW deadline risks, and mentions do NOT bypass Quiet Hours.
        assertThat(QuietHoursEvaluator.evaluate(bypassOn, insideQuiet, Category.CI_FAILURE,
                EventTypes.CI_FAILURE_SUMMARIZED, null)).isEqualTo(Decision.SUPPRESS_QUIET_HOURS);
        assertThat(QuietHoursEvaluator.evaluate(bypassOn, insideQuiet, Category.DEADLINE_RISK,
                EventTypes.RISK_DEADLINE_FLAGGED, Severity.MEDIUM)).isEqualTo(Decision.SUPPRESS_QUIET_HOURS);
        assertThat(QuietHoursEvaluator.evaluate(bypassOn, insideQuiet, Category.DEADLINE_RISK,
                EventTypes.RISK_DEADLINE_FLAGGED, Severity.LOW)).isEqualTo(Decision.SUPPRESS_QUIET_HOURS);
        assertThat(QuietHoursEvaluator.evaluate(bypassOn, insideQuiet, Category.MENTION,
                "task.comment_mentioned", null)).isEqualTo(Decision.SUPPRESS_QUIET_HOURS);

        // With criticalBypassEnabled=false, even CI failure and HIGH deadline risk are suppressed.
        assertThat(QuietHoursEvaluator.evaluate(bypassOff, insideQuiet, Category.CI_FAILURE, EventTypes.CI_TASK_FAILED, null))
                .isEqualTo(Decision.SUPPRESS_QUIET_HOURS);
        assertThat(QuietHoursEvaluator.evaluate(bypassOff, insideQuiet, Category.DEADLINE_RISK,
                EventTypes.RISK_DEADLINE_FLAGGED, Severity.HIGH)).isEqualTo(Decision.SUPPRESS_QUIET_HOURS);
    }

    @Test
    void snoozeAndPushDisabledBehavior() {
        Instant now = Instant.parse("2026-12-20T12:00:00Z");
        PushSettings snoozed = new PushSettings(UTC, true, false, LocalTime.of(22, 0), LocalTime.of(7, 0),
                true, now.plusSeconds(600));
        PushSettings expired = new PushSettings(UTC, true, false, LocalTime.of(22, 0), LocalTime.of(7, 0),
                true, now.minusSeconds(1));
        PushSettings disabled = new PushSettings(UTC, false, false, LocalTime.of(22, 0), LocalTime.of(7, 0),
                true, null);

        assertThat(QuietHoursEvaluator.evaluate(snoozed, now, Category.MENTION, "task.comment_mentioned", null))
                .isEqualTo(Decision.SUPPRESS_SNOOZED);
        assertThat(QuietHoursEvaluator.evaluate(snoozed, now, Category.CI_FAILURE, EventTypes.CI_TASK_FAILED, null))
                .isEqualTo(Decision.DELIVER_CRITICAL_BYPASS);
        assertThat(QuietHoursEvaluator.evaluate(expired, now, Category.MENTION, "task.comment_mentioned", null))
                .isEqualTo(Decision.DELIVER);
        // Global pushEnabled=false suppresses even critical alerts.
        assertThat(QuietHoursEvaluator.evaluate(disabled, now, Category.CI_FAILURE, EventTypes.CI_TASK_FAILED, null))
                .isEqualTo(Decision.SUPPRESS_DISABLED);
    }
}
