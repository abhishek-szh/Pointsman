package io.pointsman.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.awaitility.Awaitility;
import org.awaitility.core.ThrowingRunnable;
import org.springframework.jdbc.core.simple.JdbcClient;

/** A fresh organization that talks to the platform through its public API only. */
final class Tenant {

    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final JdbcClient DB = Platform.JDBC;

    record Response(int status, JsonNode body) {
    }

    private final String token;

    Tenant() {
        String email = UUID.randomUUID() + "@example.com";
        Response r = send("POST", "/auth/register", null, """
                {"email":"%s","password":"integration-tests","displayName":"IT","organizationName":"IT"}""".formatted(email));
        assertThat(r.status()).isEqualTo(201);
        token = r.body().get("accessToken").asText();
    }

    static Response send(String method, String path, String token, String body) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + Platform.CONTROL_PLANE.port() + "/api/v1" + path))
                .timeout(Duration.ofSeconds(60)).header("Content-Type", "application/json")
                .method(method, body == null ? BodyPublishers.noBody() : BodyPublishers.ofString(body));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        try {
            HttpResponse<String> response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
            return new Response(response.statusCode(), MAPPER.readTree(response.body()));
        } catch (Exception e) {
            throw new IllegalStateException(method + " " + path, e);
        }
    }

    /** Opens the live-update stream and returns its lines; the stream ends when the server closes it. */
    Stream<String> events() throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + Platform.CONTROL_PLANE.port() + "/api/v1/events"))
                .header("Authorization", "Bearer " + token).build();
        HttpResponse<Stream<String>> response = HTTP.send(request, HttpResponse.BodyHandlers.ofLines());
        assertThat(response.statusCode()).isEqualTo(200);
        return response.body();
    }

    Response call(String method, String path, String body) {
        return send(method, path, token, body);
    }

    JsonNode ok(String method, String path, String body) {
        Response r = call(method, path, body);
        assertThat(r.status()).as(method + " " + path + " " + r.body()).isBetween(200, 299);
        return r.body();
    }

    private UUID create(String path, String body) {
        return UUID.fromString(ok("POST", path, body).get("id").asText());
    }

    UUID job(String taskType, String payload) {
        return job(taskType, payload, "");
    }

    /** @param extra further JSON members, starting with a comma */
    UUID job(String taskType, String payload, String extra) {
        return create("/jobs", "{\"taskType\":\"%s\",\"payload\":%s%s}".formatted(taskType, payload, extra));
    }

    UUID queue(String settings) {
        return create("/queues", "{\"name\":\"%s\",\"maxDepth\":1000,\"paused\":false%s}".formatted(UUID.randomUUID(), settings));
    }

    UUID retryPolicy(int attempts, long delayMs) {
        return create("/retry-policies", """
                {"name":"%s","maxAttempts":%d,"initialDelayMs":%d,"multiplier":2,"maxDelayMs":60000,"deadLetter":true}"""
                .formatted(UUID.randomUUID(), attempts, delayMs));
    }

    UUID schedule(String body) {
        return create("/schedules", body);
    }

    /** Creates and activates a workflow. */
    UUID workflow(String nodes, String edges) {
        UUID id = create("/workflows", "{\"name\":\"%s\",\"graph\":{\"nodes\":[%s],\"edges\":[%s]}}".formatted(UUID.randomUUID(), nodes, edges));
        ok("POST", "/workflows/" + id + "/activate", null);
        return id;
    }

    UUID run(UUID workflow, String input) {
        return create("/workflows/" + workflow + "/runs", "{\"input\":%s}".formatted(input));
    }

    static String status(UUID job) {
        return DB.sql("SELECT status FROM jobs WHERE id = ?").param(job).query(String.class).single();
    }

    static int attempts(UUID job) {
        return DB.sql("SELECT attempt FROM jobs WHERE id = ?").param(job).query(Integer.class).single();
    }

    static List<String> workersOf(Collection<UUID> jobs) {
        return DB.sql("SELECT w.name FROM job_executions e JOIN workers w ON w.id = e.worker_id WHERE e.job_id IN (:jobs)").param("jobs", jobs)
                .query(String.class).list();
    }

    static void await(Duration atMost, ThrowingRunnable assertion) {
        Awaitility.await().atMost(atMost).pollInterval(Duration.ofMillis(100)).untilAsserted(assertion);
    }

    static void awaitStatus(UUID job, String status) {
        awaitAll(List.of(job), status, Duration.ofSeconds(40));
    }

    static void awaitAll(Collection<UUID> jobs, String status, Duration atMost) {
        await(atMost, () -> assertThat(DB.sql("SELECT status, count(*) AS n FROM jobs WHERE id IN (:ids) GROUP BY status").param("ids", jobs)
                .query((rs, n) -> rs.getString(1) + "=" + rs.getInt(2)).list()).containsExactly(status + "=" + jobs.size()));
    }
}
