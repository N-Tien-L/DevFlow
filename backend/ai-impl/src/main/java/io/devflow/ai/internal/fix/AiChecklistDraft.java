package io.devflow.ai.internal.fix;

import java.util.List;

/**
 * The raw JSON answer the model is asked for when proposing a checklist (T-060 D2).
 *
 * <p>Deliberately unvalidated: {@link AiChecklistValidator} enforces 1-10 items of 1-255 characters and rejects the
 * whole answer instead of truncating it or dropping items.
 *
 * @param cause why the CI failed, null or empty without a CI failure. It comes first so that the model settles the
 *              cause before it writes the items; it is never shown
 * @param items proposed checklist item texts
 */
record AiChecklistDraft(String cause, List<String> items) {

    AiChecklistDraft(List<String> items) {
        this(null, items);
    }
}
