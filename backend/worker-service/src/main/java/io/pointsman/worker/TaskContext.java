package io.pointsman.worker;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * What a handler gets to know about its job.
 *
 * @param idempotencyKey identical for every attempt of the job
 * @param config         settings from the workflow node or the submitted payload
 * @param input          input of the workflow run
 * @param upstream       results of the direct predecessors by node key
 * @param log            writes a line to the job's execution log
 */
public record TaskContext(UUID jobId, UUID organizationId, int attempt, String idempotencyKey, JsonNode config, JsonNode input, JsonNode upstream,
                          Consumer<String> log) {

    public String requireText(String field) throws PermanentTaskException {
        String value = config.path(field).asText("");
        if (value.isBlank()) {
            throw new PermanentTaskException("'" + field + "' is required");
        }
        return value;
    }

    public long requireLong(String field, long min, long max) throws PermanentTaskException {
        JsonNode value = config.path(field);
        if (!value.isIntegralNumber() || value.asLong() < min || value.asLong() > max) {
            throw new PermanentTaskException("'%s' must be a whole number from %d to %d".formatted(field, min, max));
        }
        return value.asLong();
    }
}
