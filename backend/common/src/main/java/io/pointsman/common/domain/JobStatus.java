package io.pointsman.common.domain;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Lifecycle of a job. {@link #sources(JobStatus)} feeds the {@code WHERE status IN (...)} guard of every status
 * update, so an illegal transition matches no row instead of corrupting state.
 */
public enum JobStatus {
    PENDING, QUEUED, RUNNING, SUCCEEDED, FAILED, RETRYING, CANCELLED, TIMED_OUT, DEAD_LETTERED;

    private static final Map<JobStatus, Set<JobStatus>> TRANSITIONS = new EnumMap<>(JobStatus.class);

    static {
        // PENDING -> SUCCEEDED/FAILED: DELAY and CONDITION nodes, which never visit a worker.
        TRANSITIONS.put(PENDING, EnumSet.of(QUEUED, CANCELLED, SUCCEEDED, FAILED));
        // QUEUED -> PENDING: handed back by a full worker, or the message was lost.
        TRANSITIONS.put(QUEUED, EnumSet.of(RUNNING, PENDING, CANCELLED));
        TRANSITIONS.put(RUNNING, EnumSet.of(SUCCEEDED, FAILED, TIMED_OUT, RETRYING, CANCELLED, DEAD_LETTERED));
        TRANSITIONS.put(RETRYING, EnumSet.of(QUEUED, CANCELLED));
        // Operator replay.
        TRANSITIONS.put(FAILED, EnumSet.of(PENDING));
        TRANSITIONS.put(TIMED_OUT, EnumSet.of(PENDING));
        TRANSITIONS.put(DEAD_LETTERED, EnumSet.of(PENDING));
        TRANSITIONS.put(SUCCEEDED, EnumSet.noneOf(JobStatus.class));
        TRANSITIONS.put(CANCELLED, EnumSet.noneOf(JobStatus.class));
    }

    public boolean canTransitionTo(JobStatus target) {
        return TRANSITIONS.get(this).contains(target);
    }

    /** Names of all states from which {@code target} may be entered. */
    public static List<String> sources(JobStatus target) {
        return Arrays.stream(values()).filter(s -> s.canTransitionTo(target)).map(Enum::name).toList();
    }

    public boolean isTerminal() {
        return switch (this) {
            case SUCCEEDED, FAILED, CANCELLED, TIMED_OUT, DEAD_LETTERED -> true;
            case PENDING, QUEUED, RUNNING, RETRYING -> false;
        };
    }
}
