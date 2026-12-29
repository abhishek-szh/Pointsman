package io.flowforge.common.messaging;

import io.flowforge.common.domain.Priority;
import java.util.List;

public final class Topics {

    public static final String JOBS_HIGH = "flowforge.jobs.high";
    public static final String JOBS_NORMAL = "flowforge.jobs.normal";
    public static final String JOBS_LOW = "flowforge.jobs.low";
    /** Second and later attempts, published only after their backoff has elapsed. */
    public static final String JOBS_RETRY = "flowforge.jobs.retry";
    public static final String JOBS_COMPLETED = "flowforge.jobs.completed";
    public static final String JOBS_FAILED = "flowforge.jobs.failed";
    public static final String WORKER_EVENTS = "flowforge.worker.events";
    /** Messages no consumer could process. Dead-lettered jobs live in PostgreSQL, not here. */
    public static final String POISON = "flowforge.messages.dlt";

    public static final List<String> ALL = List.of(
            JOBS_HIGH, JOBS_NORMAL, JOBS_LOW, JOBS_RETRY, JOBS_COMPLETED, JOBS_FAILED, WORKER_EVENTS, POISON);

    private Topics() {
    }

    public static String forDispatch(Priority priority, boolean retry) {
        if (retry) {
            return JOBS_RETRY;
        }
        return switch (priority) {
            case HIGH -> JOBS_HIGH;
            case NORMAL -> JOBS_NORMAL;
            case LOW -> JOBS_LOW;
        };
    }
}
