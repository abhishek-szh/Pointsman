package io.flowforge.scheduler;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Moves outbox rows to Kafka. Rows are deleted only after the broker acknowledged them, in the transaction that locked
 * them. A crash in between publishes a batch twice, which consumers tolerate.
 */
@Component
class OutboxRelay {

    private record Row(long id, String topic, Integer partitionNo, String messageKey, String payload, String correlationId, String traceParent) {
    }

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
    private static final int BATCH = 500;

    private final JdbcClient jdbc;
    private final KafkaTemplate<String, String> kafka;
    private final TransactionTemplate transaction;
    private final Counter published;
    private final Counter failed;

    OutboxRelay(JdbcClient jdbc, KafkaTemplate<String, String> kafka, TransactionTemplate transaction, MeterRegistry meters) {
        this.jdbc = jdbc;
        this.kafka = kafka;
        this.transaction = transaction;
        this.published = meters.counter("flowforge.outbox.published");
        this.failed = meters.counter("flowforge.outbox.failed");
    }

    @Scheduled(fixedDelay = 25)
    void relay() {
        Integer sent;
        do {
            sent = transaction.execute(tx -> relayBatch());
        } while (sent != null && sent == BATCH);
    }

    private int relayBatch() {
        List<Row> rows = jdbc.sql("SELECT * FROM outbox_events ORDER BY id LIMIT ? FOR UPDATE SKIP LOCKED").param(BATCH).query(Row.class).list();
        if (rows.isEmpty()) {
            return 0;
        }
        Map<Long, CompletableFuture<?>> sends = new LinkedHashMap<>();
        for (Row row : rows) {
            try {
                sends.put(row.id(), kafka.send(toRecord(row)));
            } catch (KafkaException e) {
                // No broker reachable. Each further send would block as long again, so leave the rest for the next round.
                log.warn("Kafka is unavailable, {} messages stay in the outbox", rows.size() - sends.size(), e);
                failed.increment();
                break;
            }
        }
        kafka.flush();
        List<Long> acknowledged = new ArrayList<>();
        sends.forEach((id, send) -> {
            try {
                send.join();
                acknowledged.add(id);
            } catch (CompletionException e) {
                log.warn("Message {} was not acknowledged and will be sent again", id, e.getCause());
                failed.increment();
            }
        });
        if (!acknowledged.isEmpty()) {
            jdbc.sql("DELETE FROM outbox_events WHERE id IN (:ids)").param("ids", acknowledged).update();
            published.increment(acknowledged.size());
        }
        return acknowledged.size();
    }

    private static ProducerRecord<String, String> toRecord(Row row) {
        var message = new ProducerRecord<>(row.topic(), row.partitionNo(), row.messageKey(), row.payload());
        if (row.correlationId() != null) {
            message.headers().add("correlation-id", row.correlationId().getBytes(StandardCharsets.UTF_8));
        }
        if (row.traceParent() != null) {
            message.headers().add("traceparent", row.traceParent().getBytes(StandardCharsets.UTF_8));
        }
        return message;
    }
}
