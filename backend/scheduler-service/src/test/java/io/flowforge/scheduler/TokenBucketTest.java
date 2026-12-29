package io.flowforge.scheduler;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class TokenBucketTest {

    @Test
    void refillsAtTheConfiguredRate() {
        assertThat(new TokenBucket(0, 600).refill(0.5).available()).isEqualTo(5);
    }

    @Test
    void idleTimeDoesNotAccumulateIntoABurst() {
        assertThat(new TokenBucket(0, 600).refill(3600).available()).isEqualTo(10);
    }

    @Test
    void slowRatesStillReachAWholeToken() {
        TokenBucket bucket = new TokenBucket(0, 6); // one every ten seconds
        assertThat(bucket.refill(9).available()).isZero();
        assertThat(bucket.refill(10).available()).isEqualTo(1);
        assertThat(bucket.refill(10).take(1).available()).isZero();
    }
}
