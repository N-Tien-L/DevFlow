package io.devflow.ai.internal.ask;

import io.devflow.ai.api.ProjectFilter;
import java.util.LinkedHashMap;
import java.util.Map;

/** A filter as a map from field name to value, holding only the conditions that are set. */
final class FilterFields {

    private FilterFields() {
    }

    static Map<String, String> of(ProjectFilter filter) {
        var fields = new LinkedHashMap<String, String>();
        fields.put("assignee", filter.assignee());
        fields.put("status", filter.status());
        fields.put("priority", filter.priority());
        fields.put("due", filter.due());
        fields.put("sprint", filter.sprint());
        fields.put("code", filter.code());
        fields.put("blocked", filter.blocked());
        fields.put("completed", filter.completed());
        fields.put("label", filter.label());
        fields.put("text", filter.text());
        fields.values().removeIf(value -> value == null);
        return fields;
    }

    static ProjectFilter toFilter(Map<String, String> fields) {
        return new ProjectFilter(fields.get("assignee"), fields.get("status"), fields.get("priority"),
                fields.get("due"), fields.get("sprint"), fields.get("code"), fields.get("blocked"),
                fields.get("completed"), fields.get("label"), fields.get("text"));
    }
}
