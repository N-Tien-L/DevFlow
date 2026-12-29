package io.devflow.notification.internal;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;

final class DigestSchedule {
    private DigestSchedule() {}

    static Instant sendAt(LocalDate date, LocalTime time, ZoneId zone) {
        var local = date.atTime(time);
        var transition = zone.getRules().getTransition(local);
        if (transition != null && transition.isGap()) {
            return transition.getInstant();
        }
        return local.atZone(zone).toInstant();
    }

    static Instant nextAfter(Instant now, LocalTime time, ZoneId zone) {
        LocalDate date = now.atZone(zone).toLocalDate();
        Instant today = sendAt(date, time, zone);
        return today.isAfter(now) ? today : sendAt(date.plusDays(1), time, zone);
    }

    static Window window(Instant now, Instant nextDue, LocalTime time, ZoneId zone) {
        LocalDate date = now.atZone(zone).toLocalDate();
        if (nextDue.isAfter(now)) {
            date = nextDue.atZone(zone).toLocalDate();
        } else if (sendAt(date, time, zone).isAfter(now)) {
            date = date.minusDays(1);
        }
        return new Window(date, sendAt(date, time, zone), date.atStartOfDay(zone).toInstant());
    }

    record Window(LocalDate date, Instant scheduledAt, Instant cutoff) {}
}
