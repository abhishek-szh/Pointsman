package io.pointsman.common.messaging;

import io.pointsman.common.domain.Priority;
import java.util.List;

public final class Topics {

    public static final String JOBS_HIGH = "pointsman.jobs.high";
    public static final String JOBS_NORMAL = "pointsman.jobs.normal";
    public static final String JOBS_LOW = "pointsman.jobs.low";
    /** Second and later attempts, published only after their backoff has elapsed. */
    public static final String JOBS_RETRY = "pointsman.jobs.retry";
    public static final String JOBS_COMPLETED = "pointsman.jobs.completed";
    public static final String JOBS_FAILED = "pointsman.jobs.failed";
    public static final String WORKER_EVENTS = "pointsman.worker.events";
    /** Messages no consumer could process. Dead-lettered jobs live in PostgreSQL, not here. */
    public static final String POISON = "pointsman.messages.dlt";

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
