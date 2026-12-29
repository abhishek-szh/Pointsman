package io.flowforge.common.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class RetrySettingsTest {

    private static final double NO_JITTER = 0.5;
    private final RetrySettings policy = new RetrySettings(4, 1000, 2, 5000, true);

    @Test
    void delayGrowsExponentiallyUpToTheCap() {
        assertThat(policy.backoff(1, NO_JITTER).toMillis()).isEqualTo(1000);
        assertThat(policy.backoff(2, NO_JITTER).toMillis()).isEqualTo(2000);
        assertThat(policy.backoff(3, NO_JITTER).toMillis()).isEqualTo(4000);
        assertThat(policy.backoff(4, NO_JITTER).toMillis()).isEqualTo(5000);
        assertThat(policy.backoff(5000, 0.999).toMillis()).as("no overflow").isEqualTo(5000);
    }

    @Test
    void jitterStaysWithinTwentyPercent() {
        assertThat(policy.backoff(1, 0).toMillis()).isEqualTo(800);
        assertThat(policy.backoff(1, 0.999999).toMillis()).isBetween(1199L, 1200L);
    }

    @Test
    void retriesUntilTheLimitThenDeadLetters() {
        assertThat(policy.afterFailure(JobStatus.FAILED, 3, true)).isEqualTo(JobStatus.RETRYING);
        assertThat(policy.afterFailure(JobStatus.FAILED, 4, true)).isEqualTo(JobStatus.DEAD_LETTERED);
    }

    @Test
    void permanentErrorsSkipRemainingAttempts() {
        assertThat(policy.afterFailure(JobStatus.FAILED, 1, false)).isEqualTo(JobStatus.DEAD_LETTERED);
    }

    @Test
    void withoutDeadLetteringTheAttemptStatusBecomesFinal() {
        var plain = new RetrySettings(1, 0, 1, 0, false);
        assertThat(plain.afterFailure(JobStatus.TIMED_OUT, 1, true)).isEqualTo(JobStatus.TIMED_OUT);
        assertThat(plain.afterFailure(JobStatus.FAILED, 1, true)).isEqualTo(JobStatus.FAILED);
    }
}
