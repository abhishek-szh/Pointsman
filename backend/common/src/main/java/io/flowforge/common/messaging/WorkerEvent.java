package io.flowforge.common.messaging;

import java.time.Instant;
import java.util.UUID;

public record WorkerEvent(int schemaVersion, UUID workerId, String name, Type type, Instant occurredAt) {

    public static final int VERSION = 1;

    /** LOST means the platform stopped receiving heartbeats; OFFLINE is an orderly shutdown. */
    public enum Type { REGISTERED, DRAINING, OFFLINE, LOST }

    public static WorkerEvent of(UUID workerId, String name, Type type) {
        return new WorkerEvent(VERSION, workerId, name, type, Instant.now());
    }
}
