package io.pointsman.worker;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Code behind one task type. Every Spring bean of this type is offered to the platform.
 *
 * <p>A handler may run more than once for the same job. Handlers with side effects should pass
 * {@link TaskContext#idempotencyKey()} on, and long-running ones must react to thread interruption, which signals
 * timeout, cancellation or a lost lease.
 */
public interface TaskHandler {

    /** Unique name in the form {@code group.action}. */
    String type();

    /**
     * @return the job result, readable by downstream nodes
     * @throws PermanentTaskException if another attempt cannot help
     * @throws Exception for anything worth retrying
     */
    JsonNode execute(TaskContext context) throws Exception;
}
