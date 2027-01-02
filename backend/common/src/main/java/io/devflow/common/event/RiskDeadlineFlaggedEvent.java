package io.devflow.common.event;

import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;

/**
 * {@code risk.deadline_flagged} — published by AI service when actual completion pace vs.
 * plan indicates a deadline is at risk (PRODUCT_SPEC.md Section 5.2b, proactive deadline
 * risk alerts). Consumed by Notification (ARCHITECTURE.md Section 4).
 *
 * @param taskId   at-risk task; {@code null} when the flag concerns a whole sprint
 * @param sprintId at-risk sprint; {@code null} when the flag concerns a single task
 * @param reason   human-readable explanation of why the deadline is at risk
 * @param severity how urgent the risk is
 * @param reasons  why, as codes that the client turns into a sentence; empty from a sender that knows none
 */
public record RiskDeadlineFlaggedEvent(
        UUID taskId, UUID sprintId, String reason, Severity severity, Instant occurredAt, List<Reason> reasons)
        implements DevFlowEvent {

    public RiskDeadlineFlaggedEvent {
        reasons = reasons == null ? List.of() : Reason.checked(reasons);
    }

    public RiskDeadlineFlaggedEvent(UUID taskId, UUID sprintId, String reason, Severity severity, Instant occurredAt) {
        this(taskId, sprintId, reason, severity, occurredAt, List.of());
    }

    public RiskDeadlineFlaggedEvent(UUID taskId, UUID sprintId, String reason, Severity severity) {
        this(taskId, sprintId, reason, severity, Instant.now());
    }

    @Override
    public String eventType() {
        return EventTypes.RISK_DEADLINE_FLAGGED;
    }

    public enum Severity {
        LOW,
        MEDIUM,
        HIGH
    }

    /** The names of the codes in the deadline-risk rules of AI, and no others. */
    public enum ReasonCode {
        OVERDUE, NOT_STARTED, NOT_FINISHED, SLOW_PACE, LARGE, URGENT, BLOCKED, CI_FAILED
    }

    /** @param hours whole hours until, or after {@link ReasonCode#OVERDUE} since, the due date */
    public record Reason(ReasonCode code, long hours) {
        /** A little more than a year. No configured window of the scan is longer. */
        public static final long MAX_HOURS = 24 * 370;

        public Reason {
            if (code == null || hours < 0 || hours > MAX_HOURS) {
                throw new IllegalArgumentException("Invalid deadline risk reason");
            }
        }

        /** An immutable copy. Each code may appear once. */
        public static List<Reason> checked(List<Reason> reasons) {
            var codes = EnumSet.noneOf(ReasonCode.class);
            if (!reasons.stream().allMatch(reason -> codes.add(reason.code()))) {
                throw new IllegalArgumentException("Repeated deadline risk reason");
            }
            return List.copyOf(reasons);
        }
    }
}
