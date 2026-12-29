package io.pointsman.controlplane.queue;

import io.pointsman.controlplane.audit.AuditService;
import io.pointsman.controlplane.security.CurrentUser;
import io.pointsman.controlplane.web.ApiException;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class QueueService {

    static final String DEFAULT = "default";

    public record QueueRequest(@NotBlank @Size(max = 80) String name, @Min(1) @Max(10_000_000) int maxDepth, @Min(1) Integer maxConcurrency,
                               @Min(1) Integer rateLimitPerMinute, boolean paused) {
    }

    public record QueueView(UUID id, String name, int maxDepth, Integer maxConcurrency, Integer rateLimitPerMinute, boolean paused,
                            long waiting, long queued, long running, Double oldestWaitingSeconds) {
    }

    public record PolicyRequest(@NotBlank @Size(max = 80) String name, @Min(1) @Max(50) int maxAttempts,
                                @Min(0) @Max(86_400_000) long initialDelayMs, @DecimalMin("1") double multiplier,
                                @Min(0) @Max(86_400_000) long maxDelayMs, boolean deadLetter) {
    }

    public record PolicyView(UUID id, String name, int maxAttempts, long initialDelayMs, double multiplier, long maxDelayMs, boolean deadLetter) {
    }

    private final QueueRepository queues;
    private final RetryPolicyRepository policies;
    private final AuditService audit;
    private final JdbcClient jdbc;

    QueueService(QueueRepository queues, RetryPolicyRepository policies, AuditService audit, JdbcClient jdbc) {
        this.queues = queues;
        this.policies = policies;
        this.audit = audit;
        this.jdbc = jdbc;
    }

    @PreAuthorize("hasRole('VIEWER')")
    @Transactional(readOnly = true)
    public List<QueueView> queues(CurrentUser user) {
        return jdbc.sql("""
                SELECT q.id, q.name, q.max_depth, q.max_concurrency, q.rate_limit_per_minute, q.paused,
                       count(j.id) FILTER (WHERE j.status IN ('PENDING', 'RETRYING')) AS waiting,
                       count(j.id) FILTER (WHERE j.status = 'QUEUED') AS queued,
                       count(j.id) FILTER (WHERE j.status = 'RUNNING') AS running,
                       extract(epoch FROM now() - min(j.available_at) FILTER (WHERE j.status IN ('PENDING', 'RETRYING') AND j.available_at <= now()))
                           ::double precision AS oldest_waiting_seconds
                FROM queues q LEFT JOIN jobs j ON j.queue_id = q.id AND j.kind = 'TASK' AND j.status IN ('PENDING', 'RETRYING', 'QUEUED', 'RUNNING')
                WHERE q.organization_id = ? GROUP BY q.id ORDER BY q.name""").param(user.organizationId()).query(QueueView.class).list();
    }

    @PreAuthorize("hasRole('ORGANIZATION_ADMIN')")
    public UUID createQueue(CurrentUser user, QueueRequest request) {
        QueueEntity queue = new QueueEntity(user.organizationId());
        apply(queue, request);
        queues.saveAndFlush(queue);
        audit.record(user, "QUEUE_CREATED", "queue", queue.id, Map.of("name", queue.name));
        return queue.id;
    }

    @PreAuthorize("hasRole('ORGANIZATION_ADMIN')")
    public void updateQueue(CurrentUser user, UUID id, QueueRequest request) {
        QueueEntity queue = queues.findByIdAndOrganizationId(id, user.organizationId()).orElseThrow(() -> ApiException.notFound("Queue"));
        requireDefaultKeepsName(queue.name, request.name());
        apply(queue, request);
        audit.record(user, "QUEUE_UPDATED", "queue", id, Map.of("name", queue.name, "paused", queue.paused));
    }

    @PreAuthorize("hasRole('ORGANIZATION_ADMIN')")
    public void deleteQueue(CurrentUser user, UUID id) {
        QueueEntity queue = queues.findByIdAndOrganizationId(id, user.organizationId()).orElseThrow(() -> ApiException.notFound("Queue"));
        requireNotDefault(queue.name);
        queues.delete(queue);
        queues.flush(); // jobs and workflow nodes referring to it make this fail
        audit.record(user, "QUEUE_DELETED", "queue", id, Map.of("name", queue.name));
    }

    @PreAuthorize("hasRole('VIEWER')")
    @Transactional(readOnly = true)
    public List<PolicyView> policies(CurrentUser user) {
        return policies.findByOrganizationIdOrderByName(user.organizationId()).stream().map(p ->
                new PolicyView(p.id, p.name, p.maxAttempts, p.initialDelayMs, p.multiplier, p.maxDelayMs, p.deadLetter)).toList();
    }

    @PreAuthorize("hasRole('DEVELOPER')")
    public UUID createPolicy(CurrentUser user, PolicyRequest request) {
        RetryPolicy policy = new RetryPolicy(user.organizationId());
        apply(policy, request);
        policies.saveAndFlush(policy);
        audit.record(user, "RETRY_POLICY_CREATED", "retry_policy", policy.id, Map.of("name", policy.name));
        return policy.id;
    }

    /** Affects jobs created from now on; existing jobs keep the settings they were created with. */
    @PreAuthorize("hasRole('DEVELOPER')")
    public void updatePolicy(CurrentUser user, UUID id, PolicyRequest request) {
        RetryPolicy policy = policies.findByIdAndOrganizationId(id, user.organizationId()).orElseThrow(() -> ApiException.notFound("Retry policy"));
        requireDefaultKeepsName(policy.name, request.name());
        apply(policy, request);
        audit.record(user, "RETRY_POLICY_UPDATED", "retry_policy", id, Map.of("name", policy.name));
    }

    @PreAuthorize("hasRole('DEVELOPER')")
    public void deletePolicy(CurrentUser user, UUID id) {
        RetryPolicy policy = policies.findByIdAndOrganizationId(id, user.organizationId()).orElseThrow(() -> ApiException.notFound("Retry policy"));
        requireNotDefault(policy.name);
        policies.delete(policy);
        policies.flush();
        audit.record(user, "RETRY_POLICY_DELETED", "retry_policy", id, Map.of("name", policy.name));
    }

    private static void apply(QueueEntity queue, QueueRequest request) {
        queue.name = request.name();
        queue.maxDepth = request.maxDepth();
        queue.maxConcurrency = request.maxConcurrency();
        queue.rateLimitPerMinute = request.rateLimitPerMinute();
        queue.paused = request.paused();
    }

    private static void apply(RetryPolicy policy, PolicyRequest request) {
        if (request.maxDelayMs() < request.initialDelayMs()) {
            throw ApiException.invalid("The maximum delay must not be shorter than the initial delay");
        }
        policy.name = request.name();
        policy.maxAttempts = request.maxAttempts();
        policy.initialDelayMs = request.initialDelayMs();
        policy.multiplier = request.multiplier();
        policy.maxDelayMs = request.maxDelayMs();
        policy.deadLetter = request.deadLetter();
    }

    private static void requireDefaultKeepsName(String current, String requested) {
        if (current.equals(DEFAULT) && !requested.equals(DEFAULT)) {
            throw ApiException.conflict("'default' cannot be renamed");
        }
    }

    private static void requireNotDefault(String name) {
        if (name.equals(DEFAULT)) {
            throw ApiException.conflict("'default' cannot be deleted");
        }
    }
}
