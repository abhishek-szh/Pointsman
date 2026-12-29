package io.flowforge.worker;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.springframework.stereotype.Component;

/** The task types this worker offers. */
@Component
class TaskHandlers {

    private final Map<String, TaskHandler> byType = new TreeMap<>();

    TaskHandlers(List<TaskHandler> handlers, WorkerProperties properties) {
        for (TaskHandler handler : handlers) {
            if (byType.put(handler.type(), handler) != null) {
                throw new IllegalStateException("Two handlers for task type " + handler.type());
            }
        }
        if (!properties.taskTypes().isEmpty()) {
            if (!byType.keySet().containsAll(properties.taskTypes())) {
                throw new IllegalStateException("Unknown task types in " + properties.taskTypes() + ", available are " + byType.keySet());
            }
            byType.keySet().retainAll(properties.taskTypes());
        }
    }

    Set<String> types() {
        return byType.keySet();
    }

    TaskHandler get(String type) {
        return byType.get(type);
    }
}
