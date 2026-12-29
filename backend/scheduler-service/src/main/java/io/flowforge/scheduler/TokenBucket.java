package io.flowforge.scheduler;

/** Token bucket stored in the queue row. Holds one second's worth of tokens, so work is paced rather than released in bursts. */
record TokenBucket(double tokens, int perMinute) {

    TokenBucket refill(double elapsedSeconds) {
        double burst = Math.max(1, perMinute / 60.0);
        return new TokenBucket(Math.min(burst, tokens + elapsedSeconds * perMinute / 60.0), perMinute);
    }

    TokenBucket take(int count) {
        return new TokenBucket(tokens - count, perMinute);
    }

    int available() {
        return (int) Math.floor(tokens);
    }
}
