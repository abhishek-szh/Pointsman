package io.pointsman.common.messaging;

import io.pointsman.common.domain.Priority;
import java.util.UUID;

/**
 * Tells a worker that a job is ready to be claimed. The payload stays in PostgreSQL: the message is only a hint, and
 * a stale or duplicate one fails the claim because {@code dispatchId} no longer matches.
 */
public record JobMessage(int schemaVersion, UUID jobId, UUID dispatchId, UUID organizationId, String taskType,
                         Priority priority, String correlationId) {

    public static final int VERSION = 1;
}
