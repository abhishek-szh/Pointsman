package io.pointsman.common.domain;

import static io.pointsman.common.domain.JobStatus.*;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class JobStatusTest {

    @Test
    void runningJobsCannotBeQueuedAgainWithoutEndingTheAttempt() {
        assertThat(RUNNING.canTransitionTo(QUEUED)).isFalse();
        assertThat(RUNNING.canTransitionTo(PENDING)).isFalse();
        assertThat(RUNNING.canTransitionTo(RETRYING)).isTrue();
    }

    @ParameterizedTest
    @EnumSource(names = {"SUCCEEDED", "CANCELLED"})
    void successAndCancellationAreFinal(JobStatus end) {
        for (JobStatus target : values()) {
            assertThat(end.canTransitionTo(target)).isFalse();
        }
    }

    @Test
    void unsuccessfulEndsCanOnlyBeReplayed() {
        for (JobStatus end : new JobStatus[] {FAILED, TIMED_OUT, DEAD_LETTERED}) {
            assertThat(end.isTerminal()).isTrue();
            for (JobStatus target : values()) {
                assertThat(end.canTransitionTo(target)).isEqualTo(target == PENDING);
            }
        }
    }

    @Test
    void onlyQueuedJobsCanStartRunning() {
        assertThat(sources(RUNNING)).containsExactly("QUEUED");
    }
}
