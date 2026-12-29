package io.pointsman.common.job;

import com.fasterxml.jackson.databind.JsonNode;
import io.pointsman.common.domain.Priority;
import io.pointsman.common.workflow.NodeType;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * A job to be stored.
 *
 * @param queueId       null for the organization's default queue
 * @param retryPolicyId null for the organization's default policy
 * @param runAt         earliest start; null for now
 */
public record NewJob(UUID organizationId, UUID runId, String nodeKey, NodeType kind, String name, String taskType,
                     UUID queueId, UUID retryPolicyId, Priority priority, JsonNode payload, long timeoutMs, Instant runAt,
                     Duration delay, String idempotencyKey, String correlationId, String traceParent) {
}
