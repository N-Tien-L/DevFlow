package io.devflow.ai.api;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * The conditions a project question is turned into. All of them must hold; {@code null} means no condition.
 *
 * @param assignee  user ID, or {@code none} for a task that nobody has
 * @param status    OPEN is everything that is not done
 * @param priority  HIGH_UP is high or urgent
 * @param due       judged in the reader's time zone, and only for unfinished tasks unless NONE;
 *                  SOON is from today to three days ahead
 * @param sprint    sprint ID, or {@code none} for a task outside every sprint
 * @param code      state of the linked pull requests and CI
 * @param blocked   YES when an unfinished task blocks it
 * @param completed done within the last seven days
 * @param label     name of a label, compared without case or accents
 * @param text      words the title or the key contains, compared without case or accents
 */
public record ProjectFilter(
        @Pattern(regexp = ID_OR_NONE) String assignee,
        @Pattern(regexp = "OPEN|TODO|IN_PROGRESS|IN_REVIEW|DONE") String status,
        @Pattern(regexp = "URGENT|HIGH_UP|MEDIUM|LOW") String priority,
        @Pattern(regexp = "OVERDUE|TODAY|SOON|THIS_WEEK|NONE") String due,
        @Pattern(regexp = ID_OR_NONE) String sprint,
        @Pattern(regexp = "CI_FAILED|PR_OPEN") String code,
        @Pattern(regexp = "YES") String blocked,
        @Pattern(regexp = "LAST_7_DAYS") String completed,
        @Size(min = 1, max = 50) String label,
        @Size(min = 1, max = 100) String text) {

    static final String ID_OR_NONE = "none|[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}";
    public static final ProjectFilter EMPTY =
            new ProjectFilter(null, null, null, null, null, null, null, null, null, null);
}
