package io.devflow.ai.internal.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/**
 * What became of one AI answer. The mapping only lets Hibernate create and validate the table;
 * {@link io.devflow.ai.internal.outcome.AnswerOutcomes} reads and writes it with SQL, because the split AI service has
 * no JPA.
 */
@Entity
@Table(name = "ai_answer_outcomes")
public class AnswerOutcomeEntity {

    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "workspace_id", nullable = false)
    private UUID workspaceId;

    @Column(nullable = false, length = 32)
    private String feature;

    @Column(nullable = false, length = 255)
    private String model;

    @Column(nullable = false, length = 16)
    private String outcome;

    @Column(name = "shown_at", nullable = false)
    private Instant shownAt;

    @Column(name = "reported_at")
    private Instant reportedAt;

    protected AnswerOutcomeEntity() {
        // Required by JPA.
    }
}
