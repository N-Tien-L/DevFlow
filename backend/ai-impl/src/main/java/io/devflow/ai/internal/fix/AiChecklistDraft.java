package io.devflow.ai.internal.fix;

import java.util.List;

/**
 * The raw JSON answer the model is asked for when proposing a checklist (T-060 D2).
 *
 * <p>Deliberately unvalidated: {@link AiChecklistValidator} enforces 1-10 items of 1-255 characters and rejects the
 * whole answer instead of truncating it or dropping items.
 *
 * @param items proposed checklist item texts
 */
record AiChecklistDraft(List<String> items) {
}
