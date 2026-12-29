package io.pointsman.worker.tasks;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import io.pointsman.worker.PermanentTaskException;
import io.pointsman.worker.TaskContext;
import io.pointsman.worker.TaskHandler;
import java.util.BitSet;
import org.springframework.stereotype.Component;

/** Counts the primes up to {@code limit}: a CPU-bound task that still reacts to interruption. */
@Component
class PrimesTask implements TaskHandler {

    @Override
    public String type() {
        return "compute.primes";
    }

    @Override
    public JsonNode execute(TaskContext context) throws PermanentTaskException, InterruptedException {
        int limit = (int) context.requireLong("limit", 2, 50_000_000);
        BitSet composite = new BitSet(limit + 1);
        int count = 0;
        for (int candidate = 2; candidate <= limit; candidate++) {
            if (composite.get(candidate)) {
                continue;
            }
            count++;
            for (long multiple = (long) candidate * candidate; multiple <= limit; multiple += candidate) {
                composite.set((int) multiple);
            }
            if (Thread.interrupted()) {
                throw new InterruptedException("Stopped at " + candidate);
            }
        }
        return JsonNodeFactory.instance.objectNode().put("limit", limit).put("primes", count);
    }
}
