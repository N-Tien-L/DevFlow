package io.devflow.ai.api;

import java.util.List;

/**
 * The caller's open assigned tasks, earliest due date first and tasks without a due date last.
 *
 * @param tasks     at most a fixed number of tasks
 * @param truncated {@code true} when more open tasks exist than were returned
 */
public record MyTasks(List<MyTask> tasks, boolean truncated) {

    public MyTasks {
        tasks = List.copyOf(tasks);
    }
}
