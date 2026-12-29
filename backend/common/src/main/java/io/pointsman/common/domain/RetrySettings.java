package io.pointsman.common.domain;

import java.time.Duration;

/** Retry configuration, copied onto each job so later policy edits do not affect work already accepted. */
public record RetrySettings(int maxAttempts, long initialDelayMs, double multiplier, long maxDelayMs, boolean deadLetter) {

    private static final double JITTER = 0.2;

    /**
     * Exponential backoff with +/-20% jitter, never above {@code maxDelayMs}.
     *
     * @param failedAttempt 1-based number of the attempt that just failed
     * @param random        value in [0, 1) that picks the jitter
     */
    public Duration backoff(int failedAttempt, double random) {
        double base = Math.min(maxDelayMs, initialDelayMs * Math.pow(multiplier, failedAttempt - 1.0));
        double jittered = base * (1 - JITTER + 2 * JITTER * random);
        return Duration.ofMillis(Math.min(maxDelayMs, Math.round(jittered)));
    }

    /** Decides where a job goes after an attempt ended with {@code attemptStatus} (FAILED or TIMED_OUT). */
    public JobStatus afterFailure(JobStatus attemptStatus, int attempt, boolean retryable) {
        if (retryable && attempt < maxAttempts) {
            return JobStatus.RETRYING;
        }
        return deadLetter ? JobStatus.DEAD_LETTERED : attemptStatus;
    }
}
