package io.devflow.ai.internal;

/** Lets the project assistant ask the chat's own classification, which stays private to this package. */
public final class ProjectQuestions {
    private ProjectQuestions() {
    }

    /** False for a greeting or a request to plan work, which the chat answers. */
    public static boolean isProjectQuestion(String question) {
        return ChatIntentClassifier.classify(question) == ChatIntentClassifier.ChatIntent.PROJECT_QA;
    }
}
