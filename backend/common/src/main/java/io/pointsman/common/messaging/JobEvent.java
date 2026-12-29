package io.pointsman.common.messaging;

import io.pointsman.common.domain.JobStatus;
import java.time.Instant;
import java.util.UUID;

/** Published after an attempt ended or a job was cancelled. {@code status} is the resulting job status. */
public record JobEvent(int schemaVersion, UUID jobId, UUID runId, UUID organizationId, String name, JobStatus status,
                       int attempt, String errorCode, String errorMessage, String correlationId, Instant occurredAt) {

    public static final int VERSION = 1;
}
