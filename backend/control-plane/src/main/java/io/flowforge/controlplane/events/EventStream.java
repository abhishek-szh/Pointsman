package io.flowforge.controlplane.events;

import io.flowforge.common.domain.JobStatus;
import io.flowforge.common.messaging.JobEvent;
import io.flowforge.common.messaging.Topics;
import io.flowforge.common.messaging.WorkerEvent;
import io.flowforge.common.support.Json;
import io.flowforge.controlplane.security.CurrentUser;
import io.flowforge.controlplane.security.SecurityProperties;
import io.flowforge.controlplane.security.Sessions;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Pushes changes to open dashboards. Every instance reads all events with its own consumer group and serves the
 * browsers connected to it. Events are bundled per second: a browser needs to know that something changed, not to
 * receive ten thousand messages during a load peak.
 */
@Component
class EventStream {

    /** @param alerts jobs that ended unsuccessfully; at most {@link #MAX_ALERTS} per update */
    record Update(int jobs, List<Alert> alerts, List<WorkerEvent> workers) {
    }

    record Alert(UUID jobId, String name, JobStatus status, String errorMessage) {
    }

    private static final class Pending {
        int jobs;
        final List<Alert> alerts = new ArrayList<>();
    }

    private record Client(CurrentUser user, SseEmitter emitter) {
    }

    private static final Logger log = LoggerFactory.getLogger(EventStream.class);
    private static final int MAX_ALERTS = 5;

    private final Json json;
    private final Sessions sessions;
    private final SecurityProperties properties;
    private final List<Client> clients = new CopyOnWriteArrayList<>();
    private final Map<UUID, Pending> pendingJobs = new HashMap<>(); // guarded by this
    private final List<WorkerEvent> pendingWorkers = new ArrayList<>(); // guarded by this

    EventStream(Json json, Sessions sessions, SecurityProperties properties) {
        this.json = json;
        this.sessions = sessions;
        this.properties = properties;
    }

    /** The stream ends after one access token lifetime; the browser then reconnects with a fresh token. */
    SseEmitter open(CurrentUser user) {
        SseEmitter emitter = new SseEmitter(properties.accessTokenTtl().toMillis());
        Client client = new Client(user, emitter);
        emitter.onCompletion(() -> clients.remove(client));
        emitter.onTimeout(emitter::complete);
        emitter.onError(e -> clients.remove(client));
        clients.add(client);
        send(client, SseEmitter.event().comment("connected"));
        return emitter;
    }

    @KafkaListener(topics = {Topics.JOBS_COMPLETED, Topics.JOBS_FAILED}, groupId = "dashboard-${random.uuid}",
            properties = "auto.offset.reset=latest")
    synchronized void onJob(String message) {
        JobEvent event = json.read(message, JobEvent.class);
        Pending pending = pendingJobs.computeIfAbsent(event.organizationId(), k -> new Pending());
        pending.jobs++;
        boolean failed = event.status().isTerminal() && event.status() != JobStatus.SUCCEEDED && event.status() != JobStatus.CANCELLED;
        if (failed && pending.alerts.size() < MAX_ALERTS) {
            pending.alerts.add(new Alert(event.jobId(), event.name(), event.status(), event.errorMessage()));
        }
    }

    @KafkaListener(topics = Topics.WORKER_EVENTS, groupId = "dashboard-${random.uuid}", properties = "auto.offset.reset=latest")
    synchronized void onWorker(String message) {
        pendingWorkers.add(json.read(message, WorkerEvent.class));
    }

    @Scheduled(fixedDelay = 1000)
    void flush() {
        Map<UUID, Pending> jobs;
        List<WorkerEvent> workers;
        synchronized (this) {
            jobs = Map.copyOf(pendingJobs);
            workers = List.copyOf(pendingWorkers);
            pendingJobs.clear();
            pendingWorkers.clear();
        }
        for (Client client : clients) {
            Pending pending = jobs.get(client.user().organizationId());
            if (pending != null || !workers.isEmpty()) {
                Update update = new Update(pending == null ? 0 : pending.jobs, pending == null ? List.of() : pending.alerts, workers);
                send(client, SseEmitter.event().name("update").data(json.write(update)));
            }
        }
    }

    /**
     * Keeps proxies from closing idle connections, finds browsers that disappeared silently, and ends the streams of
     * sessions that were revoked in the meantime.
     */
    @Scheduled(fixedDelay = 10_000)
    void keepAlive() {
        for (Client client : clients) {
            if (sessions.isActive(client.user().sessionId())) {
                send(client, SseEmitter.event().comment("ping"));
            } else {
                clients.remove(client);
                client.emitter().complete();
            }
        }
    }

    private void send(Client client, SseEmitter.SseEventBuilder event) {
        try {
            client.emitter().send(event);
        } catch (IOException | IllegalStateException e) {
            log.debug("Dropping a disconnected dashboard", e);
            clients.remove(client);
        }
    }
}
