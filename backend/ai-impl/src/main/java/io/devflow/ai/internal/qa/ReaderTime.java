package io.devflow.ai.internal.qa;

import io.devflow.ai.internal.exception.AiApiException;
import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;

/** The moment of a question and the zone whose calendar its reader uses. */
public record ReaderTime(Instant now, ZoneId zone) {

    public static final int MAX_ZONE_LENGTH = 64;

    /** @throws AiApiException 400 {@code INVALID_TIME_ZONE}, the code that Board uses for the same mistake */
    public static ZoneId zone(String timeZone, ZoneId fallback) {
        if (timeZone == null || timeZone.isBlank()) {
            return fallback;
        }
        String id = timeZone.strip();
        if (id.length() <= MAX_ZONE_LENGTH) {
            try {
                return ZoneId.of(id);
            } catch (DateTimeException unknown) {
                // Answered below, without repeating what the client sent.
            }
        }
        throw AiApiException.badRequest("INVALID_TIME_ZONE", "timeZone must be a known IANA time zone.");
    }

    LocalDate today() {
        return dateOf(now);
    }

    LocalDate dateOf(Instant instant) {
        return LocalDate.ofInstant(instant, zone);
    }

    /** Weeks run from Monday to Sunday. */
    boolean isThisWeek(Instant instant) {
        LocalDate monday = today().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        LocalDate date = dateOf(instant);
        return !date.isBefore(monday) && date.isBefore(monday.plusWeeks(1));
    }
}
