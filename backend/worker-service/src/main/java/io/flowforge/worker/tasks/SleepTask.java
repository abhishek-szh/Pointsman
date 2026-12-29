package io.flowforge.worker.tasks;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import io.flowforge.worker.PermanentTaskException;
import io.flowforge.worker.TaskContext;
import io.flowforge.worker.TaskHandler;
import org.springframework.stereotype.Component;

/** Waits for {@code durationMs}. */
@Component
class SleepTask implements TaskHandler {

    @Override
    public String type() {
        return "sleep";
    }

    @Override
    public JsonNode execute(TaskContext context) throws PermanentTaskException, InterruptedException {
        long duration = context.requireLong("durationMs", 0, 86_400_000);
        context.log().accept("Sleeping for " + duration + " ms");
        Thread.sleep(duration);
        return JsonNodeFactory.instance.objectNode().put("sleptMs", duration);
    }
}
