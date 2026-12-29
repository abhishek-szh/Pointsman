package io.flowforge.worker;

import io.flowforge.common.job.ExecutionStore.Claim;
import java.time.Duration;

/** A running attempt and the reasons for which it may be stopped from outside its thread. */
final class Attempt {

    enum StopReason { TIMED_OUT, CANCELLED, LEASE_LOST, SHUTDOWN }

    private final Claim claim;
    private volatile long leaseDeadline;
    private Thread handlerThread; // guarded by this; set only while the handler itself runs
    private StopReason stopReason; // guarded by this

    Attempt(Claim claim, long claimedAt, Duration lease) {
        this.claim = claim;
        this.leaseDeadline = claimedAt + lease.toNanos();
    }

    Claim claim() {
        return claim;
    }

    /** @param requestedAt {@link System#nanoTime()} from before the renewal, so the local view is never too optimistic */
    void leaseRenewed(long requestedAt, Duration lease) {
        leaseDeadline = requestedAt + lease.toNanos();
    }

    boolean leaseExpired() {
        return System.nanoTime() - leaseDeadline > 0;
    }

    /** Interrupts the handler. The first reason wins. Has no effect once the handler has returned. */
    synchronized void stop(StopReason reason) {
        if (stopReason == null) {
            stopReason = reason;
        }
        if (handlerThread != null) {
            handlerThread.interrupt();
        }
    }

    /** @throws InterruptedException if the attempt was stopped before the handler could start */
    synchronized void handlerStarts() throws InterruptedException {
        if (stopReason != null) {
            throw new InterruptedException("Stopped before start");
        }
        handlerThread = Thread.currentThread();
    }

    /** After this, no late interrupt can disturb storing the result. */
    synchronized StopReason handlerEnded() {
        handlerThread = null;
        Thread.interrupted();
        return stopReason;
    }
}
