package io.flowforge.controlplane.job;

import com.fasterxml.jackson.databind.JsonNode;
import io.flowforge.common.domain.JobStatus;
import io.flowforge.common.domain.Priority;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

final class JobDtos {

    private JobDtos() {
    }

    /** @param runAt earliest start; omit to run immediately */
    record SubmitRequest(@Size(max = 120) String name, @NotBlank @Pattern(regexp = "[a-z0-9._-]{1,80}") String taskType, JsonNode payload,
                         UUID queueId, UUID retryPolicyId, Priority priority, @Min(100) @Max(86_400_000) Long timeoutMs, Instant runAt) {
    }

    record JobFilter(List<JobStatus> status, Priority priority, String taskType, UUID queueId, UUID workerId, String search) {
    }

    record JobSummary(UUID id, String name, String kind, String taskType, String status, String priority, String queueName, int attempt,
                      int maxAttempts, UUID runId, String errorCode, String errorMessage, Instant availableAt, Instant createdAt,
                      Instant startedAt, Instant finishedAt) {
    }

    record ExecutionView(UUID id, int attempt, String status, UUID workerId, String workerName, Instant startedAt, Instant finishedAt,
                         Instant leaseExpiresAt, String errorCode, String errorMessage) {
    }

    record JobView(JobSummary job, JsonNode payload, JsonNode result, String correlationId, String idempotencyKey, long timeoutMs,
                   boolean cancelRequested, List<ExecutionView> executions) {
    }

    record LogView(long id, int attempt, String level, String message, Instant createdAt) {
    }
}
