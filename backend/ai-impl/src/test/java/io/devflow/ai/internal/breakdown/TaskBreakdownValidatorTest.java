package io.devflow.ai.internal.breakdown;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.devflow.ai.api.TaskBreakdownProposal;
import io.devflow.ai.api.TaskBreakdownProposal.ProposedTask;
import io.devflow.ai.internal.llm.AiMalformedOutputException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("TaskBreakdownValidator: proposal contract and normalization")
class TaskBreakdownValidatorTest {

    @Test
    void acceptsAndNormalizesAValidProposal() {
        TaskBreakdownProposal normalized = TaskBreakdownValidator.normalize(proposal(
                new ProposedTask("  Add   login\tform\u0007 ", "  Build the form.\r\nValidate input.  ",
                        List.of("  Create  component ", "Wire API")),
                task("Second"), task("Third")));

        ProposedTask first = normalized.subtasks().get(0);
        assertThat(first.title()).isEqualTo("Add login form");
        assertThat(first.description()).isEqualTo("Build the form.\nValidate input.");
        assertThat(first.checklist()).containsExactly("Create component", "Wire API");
        assertThat(normalized.subtasks()).hasSize(3);
    }

    @Test
    void acceptsTheBoundsExactly() {
        String title = "t".repeat(TaskBreakdownProposal.MAX_TITLE_LENGTH);
        String description = "d".repeat(TaskBreakdownProposal.MAX_DESCRIPTION_LENGTH);
        List<String> checklist = Collections.nCopies(TaskBreakdownProposal.MAX_CHECKLIST_ITEMS,
                "c".repeat(TaskBreakdownProposal.MAX_CHECKLIST_ITEM_LENGTH));
        ProposedTask max = new ProposedTask(title, description, checklist);

        assertThat(TaskBreakdownValidator.normalize(proposal(max, max, max, max, max)).subtasks()).hasSize(5);
    }

    @Test
    void rejectsSubtaskCountOutsideThreeToFive() {
        assertRejected(proposal(task("A"), task("B")));
        assertRejected(proposal(task("A"), task("B"), task("C"), task("D"), task("E"), task("F")));
        assertRejected(new TaskBreakdownProposal(null));
        assertRejected(new TaskBreakdownProposal(Arrays.asList(task("A"), null, task("C"))));
    }

    @Test
    void rejectsMissingOrOversizedFields() {
        assertRejected(proposal(new ProposedTask("   ", "desc", List.of("step")), task("B"), task("C")));
        assertRejected(proposal(new ProposedTask(null, "desc", List.of("step")), task("B"), task("C")));
        assertRejected(proposal(new ProposedTask("t".repeat(101), "desc", List.of("step")), task("B"), task("C")));
        assertRejected(proposal(new ProposedTask("Title", "", List.of("step")), task("B"), task("C")));
        assertRejected(proposal(new ProposedTask("Title", "d".repeat(501), List.of("step")), task("B"), task("C")));
    }

    @Test
    void rejectsInvalidChecklists() {
        assertRejected(proposal(new ProposedTask("Title", "desc", null), task("B"), task("C")));
        assertRejected(proposal(new ProposedTask("Title", "desc", List.of()), task("B"), task("C")));
        assertRejected(proposal(new ProposedTask("Title", "desc", Collections.nCopies(7, "step")),
                task("B"), task("C")));
        assertRejected(proposal(new ProposedTask("Title", "desc", List.of("ok", " ")), task("B"), task("C")));
        assertRejected(proposal(new ProposedTask("Title", "desc", Arrays.asList("ok", null)), task("B"), task("C")));
        assertRejected(proposal(new ProposedTask("Title", "desc", List.of("c".repeat(121))), task("B"), task("C")));
    }

    @Test
    void deterministicFallbackProposalPassesValidation() {
        assertThat(TaskBreakdownValidator.normalize(DeterministicTaskBreakdownResponder.PROPOSAL))
                .isEqualTo(DeterministicTaskBreakdownResponder.PROPOSAL);
    }

    @Test
    void validateWithDetailsReturnsNormalizedProposalWhenValid() {
        TaskBreakdownProposal input = proposal(
                new ProposedTask("  Add   login\tform\u0007 ", "  Build the form.\r\nValidate input.  ",
                        List.of("  Create  component ")),
                task("Second"), task("Third"));

        TaskBreakdownValidator.ValidationResult result = TaskBreakdownValidator.validateWithDetails(input);

        assertThat(result.valid()).isTrue();
        assertThat(result.errors()).isEmpty();
        assertThat(result.normalized()).isNotNull();
        assertThat(result.normalized().subtasks().get(0).title()).isEqualTo("Add login form");
        assertThat(result.normalized().subtasks().get(0).description()).isEqualTo("Build the form.\nValidate input.");
        assertThat(result.normalized().subtasks().get(0).checklist()).containsExactly("Create component");
    }

    @Test
    void validateWithDetailsHandlesNullProposalAndNullSubtasks() {
        TaskBreakdownValidator.ValidationResult nullProposal = TaskBreakdownValidator.validateWithDetails(null);
        TaskBreakdownValidator.ValidationResult nullSubtasks =
                TaskBreakdownValidator.validateWithDetails(new TaskBreakdownProposal(null));

        assertThat(nullProposal.valid()).isFalse();
        assertThat(nullProposal.normalized()).isNull();
        assertThat(nullProposal.errors()).containsExactly(
                "[HARD] subtasks: missing subtasks array (allowed 3-5).");
        assertThat(nullSubtasks.errors()).isEqualTo(nullProposal.errors());
    }

    @Test
    void validateWithDetailsCollectsAllHardViolationsAcrossSubtasksAndChecklistItems() {
        String longTitle = "t".repeat(107);
        String longDescription = "d".repeat(512);
        String longChecklistItem = "c".repeat(125);
        List<String> oversizedChecklist = Arrays.asList(
                "ok-1", "   ", "ok-3", longChecklistItem, "ok-5", null, "ok-7");

        TaskBreakdownProposal invalid = new TaskBreakdownProposal(Arrays.asList(
                new ProposedTask(longTitle, longDescription, List.of()),
                new ProposedTask("   ", null, oversizedChecklist)));

        TaskBreakdownValidator.ValidationResult result = TaskBreakdownValidator.validateWithDetails(invalid);

        assertThat(result.valid()).isFalse();
        assertThat(result.normalized()).isNull();
        assertThat(result.errors()).allMatch(err -> err.startsWith("[HARD] "));
        assertThat(result.errors()).anySatisfy(err -> assertThat(err)
                .contains("subtasks:", "count is 2", "allowed 3-5").containsIgnoringCase("add"));
        assertThat(result.errors()).anySatisfy(err -> assertThat(err)
                .contains("subtasks[0].title:", "107", "100", "7"));
        assertThat(result.errors()).anySatisfy(err -> assertThat(err)
                .contains("subtasks[0].description:", "512", "500", "12"));
        assertThat(result.errors()).anySatisfy(err -> assertThat(err)
                .contains("subtasks[0].checklist:", "has 0 items", "allowed 1-6"));
        assertThat(result.errors()).anySatisfy(err -> assertThat(err)
                .contains("subtasks[1].title:", "empty", "1-100"));
        assertThat(result.errors()).anySatisfy(err -> assertThat(err)
                .contains("subtasks[1].description:", "empty", "1-500"));
        assertThat(result.errors()).anySatisfy(err -> assertThat(err)
                .contains("subtasks[1].checklist:", "has 7 items", "allowed 1-6"));
        assertThat(result.errors()).anySatisfy(err -> assertThat(err)
                .contains("subtasks[1].checklist[1]:", "empty", "1-120"));
        assertThat(result.errors()).anySatisfy(err -> assertThat(err)
                .contains("subtasks[1].checklist[3]:", "125", "120", "5"));
        assertThat(result.errors()).anySatisfy(err -> assertThat(err)
                .contains("subtasks[1].checklist[5]:", "empty", "1-120"));
        assertThat(result.errors()).hasSize(10);
    }

    @Test
    void validateWithDetailsReportsTooManySubtasksAndNullEntryWithoutStopping() {
        TaskBreakdownProposal invalid = new TaskBreakdownProposal(Arrays.asList(
                task("A"), null, task("C"), task("D"), task("E"),
                new ProposedTask("   ", "desc", List.of("step"))));

        TaskBreakdownValidator.ValidationResult result = TaskBreakdownValidator.validateWithDetails(invalid);

        assertThat(result.valid()).isFalse();
        assertThat(result.errors()).hasSize(3);
        assertThat(result.errors()).anySatisfy(err -> assertThat(err)
                .contains("subtasks:", "count is 6", "allowed 3-5").containsIgnoringCase("merge"));
        assertThat(result.errors()).anySatisfy(err -> assertThat(err)
                .contains("subtasks[1]:", "null"));
        assertThat(result.errors()).anySatisfy(err -> assertThat(err)
                .contains("subtasks[5].title:", "empty"));
    }

    @Test
    void neverEchoesRawProposalTextInErrorsOrThrownException() {
        String titleCanary = "SECRET-TITLE-CANARY-" + "x".repeat(90);
        String descCanary = "SECRET-DESC-CANARY-" + "y".repeat(500);
        String itemCanary = "SECRET-ITEM-CANARY-" + "z".repeat(120);
        TaskBreakdownProposal invalid = proposal(
                new ProposedTask(titleCanary, descCanary, List.of(itemCanary)));

        TaskBreakdownValidator.ValidationResult result = TaskBreakdownValidator.validateWithDetails(invalid);
        String joined = String.join("\n", result.errors());

        assertThat(joined).doesNotContain("SECRET-TITLE-CANARY", "SECRET-DESC-CANARY", "SECRET-ITEM-CANARY");
        assertThatThrownBy(() -> TaskBreakdownValidator.normalize(invalid))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessage(String.join("; ", result.errors()))
                .satisfies(ex -> assertThat(ex.getMessage())
                        .doesNotContain("SECRET-TITLE-CANARY", "SECRET-DESC-CANARY", "SECRET-ITEM-CANARY"));
    }

    @Test
    void normalizeCapsExceptionMessageWhenMoreThanTwelveErrors() {
        List<ProposedTask> invalidTasks = Collections.nCopies(5, new ProposedTask("   ", "", List.of()));
        TaskBreakdownProposal invalid = new TaskBreakdownProposal(invalidTasks);

        TaskBreakdownValidator.ValidationResult result = TaskBreakdownValidator.validateWithDetails(invalid);
        assertThat(result.valid()).isFalse();
        assertThat(result.errors()).hasSize(15);

        String expectedMessage = String.join("; ", result.errors().subList(0, 12)) + "; (+3 more)";
        assertThatThrownBy(() -> TaskBreakdownValidator.normalize(invalid))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessage(expectedMessage);
    }

    private static void assertRejected(TaskBreakdownProposal proposal) {
        assertThatThrownBy(() -> TaskBreakdownValidator.normalize(proposal))
                .isInstanceOf(AiMalformedOutputException.class);
    }

    private static TaskBreakdownProposal proposal(ProposedTask... tasks) {
        return new TaskBreakdownProposal(new ArrayList<>(List.of(tasks)));
    }

    private static ProposedTask task(String title) {
        return new ProposedTask(title, "Do the " + title + " part.", List.of("Step one", "Step two"));
    }
}
