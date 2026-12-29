package io.flowforge.common.messaging;

import io.flowforge.common.support.Json;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Transactional outbox. A message is stored in the same transaction as the state change it announces; the relay in
 * the scheduler service moves it to Kafka. Delivery is therefore at-least-once and never ahead of the database.
 */
@Component
@Transactional(propagation = Propagation.MANDATORY)
public class Outbox {

    private final JdbcClient jdbc;
    private final Json json;

    public Outbox(JdbcClient jdbc, Json json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public void job(String topic, int partition, JobMessage message, String traceParent) {
        write(topic, partition, message.jobId(), message, message.correlationId(), traceParent);
    }

    public void jobEvent(JobEvent event, String traceParent) {
        String topic = switch (event.status()) {
            case SUCCEEDED -> Topics.JOBS_COMPLETED;
            default -> Topics.JOBS_FAILED;
        };
        write(topic, null, event.jobId(), event, event.correlationId(), traceParent);
    }

    public void workerEvent(WorkerEvent event) {
        write(Topics.WORKER_EVENTS, null, event.workerId(), event, null, null);
    }

    private void write(String topic, Integer partition, UUID key, Object payload, String correlationId, String traceParent) {
        jdbc.sql("""
                INSERT INTO outbox_events (topic, partition_no, message_key, payload, correlation_id, trace_parent)
                VALUES (:topic, :partition, :key, :payload, :correlationId, :traceParent)""")
                .param("topic", topic).param("partition", partition, java.sql.Types.INTEGER).param("key", key.toString())
                .param("payload", json.write(payload))
                .param("correlationId", correlationId, java.sql.Types.VARCHAR)
                .param("traceParent", traceParent, java.sql.Types.VARCHAR)
                .update();
    }
}
