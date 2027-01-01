package io.devflow.ai.internal.plan;

import java.util.List;

record SplitTask(String title, String description, List<String> checklist) {
    SplitTask {
        checklist = checklist == null ? List.of() : List.copyOf(checklist);
    }
}
