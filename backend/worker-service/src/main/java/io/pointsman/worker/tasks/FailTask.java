package io.pointsman.worker.tasks;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import io.pointsman.worker.PermanentTaskException;
import io.pointsman.worker.TaskContext;
import io.pointsman.worker.TaskHandler;
import java.io.IOException;
import org.springframework.stereotype.Component;

/** Fails the first {@code failures} attempts, for trying out retry policies. With {@code permanent}, no retry follows. */
@Component
class FailTask implements TaskHandler {

    @Override
    public String type() {
        return "test.fail";
    }

    @Override
    public JsonNode execute(TaskContext context) throws PermanentTaskException, IOException {
        long failures = context.requireLong("failures", 0, 1000);
        if (context.config().path("permanent").asBoolean()) {
            throw new PermanentTaskException("Configured to fail permanently");
        }
        if (context.attempt() <= failures) {
            throw new IOException("Configured to fail on attempt " + context.attempt());
        }
        return JsonNodeFactory.instance.objectNode().put("succeededOnAttempt", context.attempt());
    }
}
