package io.devflow.notification.internal;

import io.devflow.common.event.EventTypes;
import io.devflow.common.event.RiskDeadlineFlaggedEvent;
import io.devflow.notification.api.NotificationPreferences.Category;
import io.devflow.notification.internal.NotificationPreferenceStore.PushSettings;
import java.time.Instant;
import java.time.LocalTime;

/**
 * Pure evaluation of push delivery enablement, Quiet Hours (daytime and overnight windows in the
 * user's {@code zoneId`), Snooze, and critical-alert bypass rules.
 */
final class QuietHoursEvaluator {

    enum Decision {
        DELIVER,
        DELIVER_CRITICAL_BYPASS,
        SUPPRESS_DISABLED,
        SUPPRESS_QUIET_HOURS,
        SUPPRESS_SNOOZED
    }

    private QuietHoursEvaluator() {
    }

    static Decision evaluate(PushSettings settings, Instant now, Category category,
            String eventType, RiskDeadlineFlaggedEvent.Severity severity) {
        if (!settings.pushEnabled()) {
            return Decision.SUPPRESS_DISABLED;
        }
        boolean snoozed = settings.snoozeUntil() != null && now.isBefore(settings.snoozeUntil());
        LocalTime localTime = now.atZone(settings.zone()).toLocalTime();
        boolean inQuietHours = settings.quietHoursEnabled()
                && isInQuietHours(localTime, settings.quietHoursStart(), settings.quietHoursEnd());
        if (!snoozed && !inQuietHours) {
            return Decision.DELIVER;
        }
        if (settings.criticalBypassEnabled() && isCritical(category, eventType, severity)) {
            return Decision.DELIVER_CRITICAL_BYPASS;
        }
        return snoozed ? Decision.SUPPRESS_SNOOZED : Decision.SUPPRESS_QUIET_HOURS;
    }

    /** Evaluates half-open window {@code [start, end)} handling both same-day and overnight ranges. */
    static boolean isInQuietHours(LocalTime localTime, LocalTime start, LocalTime end) {
        if (localTime == null || start == null || end == null || start.equals(end)) {
            return false;
        }
        if (start.isBefore(end)) {
            return !localTime.isBefore(start) && localTime.isBefore(end);
        }
        return !localTime.isBefore(start) || localTime.isBefore(end);
    }

    static boolean isCritical(Category category, String eventType, RiskDeadlineFlaggedEvent.Severity severity) {
        return (category == Category.CI_FAILURE && EventTypes.CI_TASK_FAILED.equals(eventType))
                || (category == Category.DEADLINE_RISK && severity == RiskDeadlineFlaggedEvent.Severity.HIGH);
    }
}
