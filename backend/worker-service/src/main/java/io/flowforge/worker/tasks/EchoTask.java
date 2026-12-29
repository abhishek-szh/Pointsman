package io.flowforge.worker.tasks;

import com.fasterxml.jackson.databind.JsonNode;
import io.flowforge.worker.TaskContext;
import io.flowforge.worker.TaskHandler;
import org.springframework.stereotype.Component;

/** Returns its configuration. Useful for wiring up workflows and for measuring the platform itself. */
@Component
class EchoTask implements TaskHandler {

    @Override
    public String type() {
        return "echo";
    }

    @Override
    public JsonNode execute(TaskContext context) {
        return context.config();
    }
}
