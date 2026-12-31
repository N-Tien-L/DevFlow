package io.devflow.ai.internal.assistant;

import org.springframework.lang.Nullable;

record AssistantFixDraft(String sign, String cause, String summary, @Nullable String reference) {
}
