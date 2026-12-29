package io.pointsman.worker.tasks;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import io.pointsman.worker.PermanentTaskException;
import io.pointsman.worker.TaskContext;
import io.pointsman.worker.TaskHandler;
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
