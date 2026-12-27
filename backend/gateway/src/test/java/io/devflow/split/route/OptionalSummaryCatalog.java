package io.devflow.split.route;

import io.devflow.split.contract.route.AppendixDRouteMatrix;
import io.devflow.split.contract.route.RouteDisposition;
import io.devflow.split.contract.route.RouteEntry;
import java.util.List;

/** The catalog with the task summary declared optional, to test how the policy treats an optional route. */
public final class OptionalSummaryCatalog {
    public static final List<RouteEntry> ENTRIES = AppendixDRouteMatrix.ENTRIES.stream()
            .map(entry -> entry.pathTemplate().equals("/api/v1/ai/tasks/{taskId}/summary")
                    ? new RouteEntry(entry.owner(), entry.method(), entry.pathTemplate(), RouteDisposition.OPTIONAL)
                    : entry)
            .toList();

    private OptionalSummaryCatalog() {}
}
