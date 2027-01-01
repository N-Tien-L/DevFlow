package io.devflow.ai.internal;

/** Lets the project assistant ask the chat's own classification, which stays private to this package. */
public final class ProjectQuestions {
    private ProjectQuestions() {
    }

    /** What a message asks for. */
    public enum Intent {
        /** A standalone greeting. */
        GREETING,
        /** A question about the project, or anything no rule reads as a request to plan. */
        PROJECT_QA,
        /** A request to plan or break down work. */
        PLAN
    }

    public static Intent intent(String question) {
        return switch (ChatIntentClassifier.classify(question)) {
            case GREETING -> Intent.GREETING;
            case PROJECT_QA -> Intent.PROJECT_QA;
            case TASK_BREAKDOWN -> Intent.PLAN;
        };
    }
}
