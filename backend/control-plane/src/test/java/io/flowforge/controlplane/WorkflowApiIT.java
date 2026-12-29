package io.flowforge.controlplane;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class WorkflowApiIT extends ApiTest {

    private String token;

    @BeforeEach
    void signIn() throws Exception {
        token = register().token();
    }

    private static String body(String revision, String nodes, String edges) {
        return "{\"name\":\"wf\",\"revision\":%s,\"graph\":{\"nodes\":[%s],\"edges\":[%s]}}".formatted(revision, nodes, edges);
    }

    private static String task(String key) {
        return "{\"key\":\"%s\",\"name\":\"%s\",\"type\":\"TASK\",\"taskType\":\"echo\",\"x\":10,\"y\":20}".formatted(key, key);
    }

    private static String edge(String from, String to) {
        return "{\"source\":\"%s\",\"target\":\"%s\"}".formatted(from, to);
    }

    @Test
    void editingAnActiveWorkflowStartsANewVersionAndLeavesTheOldOneAlone() throws Exception {
        UUID id = call("POST", "/workflows", token, body("null", task("a") + "," + task("b"), edge("a", "b"))).id();
        Response active = call("POST", "/workflows/" + id + "/activate", token, null);
        assertThat(active.body().get("versionStatus").asText()).isEqualTo("PUBLISHED");

        String revision = active.body().get("revision").asText();
        Response edited = call("PUT", "/workflows/" + id, token, body(revision, task("a") + "," + task("c"), ""));
        assertThat(edited.status()).isEqualTo(200);
        assertThat(edited.body().get("version").asInt()).isEqualTo(2);
        assertThat(edited.body().get("activeVersion").asInt()).isEqualTo(1);
        // same keys again: replaces the draft in place
        Response again = call("PUT", "/workflows/" + id, token, body(edited.body().get("revision").asText(), task("a") + "," + task("c"), edge("a", "c")));
        assertThat(again.body().get("version").asInt()).isEqualTo(2);

        var first = call("GET", "/workflows/" + id + "?version=1", token, null).body().get("graph");
        assertThat(first.get("nodes").findValuesAsText("key")).containsExactly("a", "b");
        assertThat(first.get("edges")).hasSize(1);

        UUID run = call("POST", "/workflows/" + id + "/runs", token, null).id();
        assertThat(call("GET", "/runs/" + run, token, null).body().get("run").get("version").asInt()).as("runs use the active version").isEqualTo(1);
    }

    @Test
    void rejectsCyclesOnSaveAndMissingConfigurationOnActivation() throws Exception {
        Response cycle = call("POST", "/workflows", token, body("null", task("a") + "," + task("b"), edge("a", "b") + "," + edge("b", "a")));
        assertThat(cycle.status()).isEqualTo(422);
        assertThat(cycle.body().get("problems").get(0).get("code").asText()).isEqualTo("CYCLE");

        Response draft = call("POST", "/workflows", token, body("null", "{\"key\":\"d\",\"name\":\"D\",\"type\":\"DELAY\"}", ""));
        assertThat(draft.status()).as("incomplete drafts can be saved").isEqualTo(201);
        assertThat(draft.body().get("problems")).hasSize(1);
        assertThat(call("POST", "/workflows/" + draft.id() + "/activate", token, null).status()).isEqualTo(422);
        assertThat(call("POST", "/workflows/" + draft.id() + "/runs", token, null).status()).isEqualTo(409);
    }

    @Test
    void concurrentEditsAreDetected() throws Exception {
        Response created = call("POST", "/workflows", token, body("null", task("a"), ""));
        String update = body(created.body().get("revision").asText(), task("b"), "");
        assertThat(call("PUT", "/workflows/" + created.id(), token, update).status()).isEqualTo(200);
        assertThat(call("PUT", "/workflows/" + created.id(), token, update).status()).isEqualTo(409);
    }

    @Test
    void pauseBlocksNewRunsUntilResumed() throws Exception {
        UUID id = call("POST", "/workflows", token, body("null", task("a"), "")).id();
        assertThat(call("POST", "/workflows/" + id + "/pause", token, null).status()).as("not active yet").isEqualTo(409);
        call("POST", "/workflows/" + id + "/activate", token, null);
        call("POST", "/workflows/" + id + "/pause", token, null);
        assertThat(call("POST", "/workflows/" + id + "/runs", token, null).status()).isEqualTo(409);
        call("POST", "/workflows/" + id + "/resume", token, null);
        UUID run = call("POST", "/workflows/" + id + "/runs", token, null).id();
        assertThat(call("POST", "/workflows/" + id + "/cancel", token, null).body().get("cancelledRuns").asInt()).isEqualTo(1);
        assertThat(call("GET", "/runs/" + run, token, null).body().get("run").get("status").asText()).isEqualTo("CANCELLED");
    }

    @Test
    void jobsAreIdempotentFilterableAndLimitedByQueueDepth() throws Exception {
        UUID queue = call("POST", "/queues", token, "{\"name\":\"small\",\"maxDepth\":2,\"paused\":true}").id();
        String job = "{\"name\":\"50%% done\",\"taskType\":\"echo\",\"priority\":\"HIGH\",\"queueId\":\"%s\"}".formatted(queue);
        Response first = perform("POST", "/jobs", token, job, null, "key-1");
        Response repeated = perform("POST", "/jobs", token, job, null, "key-1");
        assertThat(first.status()).isEqualTo(201);
        assertThat(repeated.status()).isEqualTo(200);
        assertThat(repeated.id()).isEqualTo(first.id());
        call("POST", "/jobs", token, job);
        assertThat(call("POST", "/jobs", token, job).status()).as("queue full").isEqualTo(429);

        assertThat(call("GET", "/jobs?status=PENDING&status=RETRYING&priority=HIGH&size=1", token, null).body().get("total").asInt()).isEqualTo(2);
        assertThat(call("GET", "/jobs?search=50%25", token, null).body().get("total").asInt()).isEqualTo(2);
        assertThat(call("GET", "/jobs?search=5_%25", token, null).body().get("total").asInt()).as("wildcards are escaped").isZero();
        assertThat(call("GET", "/jobs/" + first.id(), token, null).body().get("job").get("queueName").asText()).isEqualTo("small");
        assertThat(call("DELETE", "/queues/" + queue, token, null).status()).as("still in use").isEqualTo(409);
    }

    @Test
    void schedulesAreValidated() throws Exception {
        String template = "{\"name\":\"s\",\"taskType\":\"echo\",\"cron\":\"%s\",\"timezone\":\"%s\",\"enabled\":true}";
        assertThat(call("POST", "/schedules", token, template.formatted("*/5 * * * *", "Europe/Berlin")).status()).isEqualTo(201);
        assertThat(call("POST", "/schedules", token, template.formatted("* * * * * *", "UTC")).status()).isEqualTo(422);
        assertThat(call("POST", "/schedules", token, template.formatted("0 0 30 2 *", "UTC")).status()).isEqualTo(422);
        assertThat(call("POST", "/schedules", token, template.formatted("0 0 * * *", "Mars/Base")).status()).isEqualTo(422);
        assertThat(call("GET", "/schedules", token, null).body().get(0).get("nextFireAt").asText()).isNotEmpty();
    }

    @Test
    void overviewReportsRealNumbers() throws Exception {
        call("POST", "/jobs", token, "{\"taskType\":\"echo\"}");
        var overview = call("GET", "/dashboard/overview?window=DAY", token, null).body();
        assertThat(overview.get("total").asInt()).isEqualTo(1);
        assertThat(overview.get("waiting").asInt()).isEqualTo(1);
        assertThat(overview.get("successRate").isNull()).as("nothing finished yet").isTrue();
        assertThat(overview.get("throughput").size()).isBetween(48, 50);
        assertThat(call("GET", "/dashboard/overview?window=DAY", token, null).body().get("computedAt")).as("cached").isEqualTo(overview.get("computedAt"));
    }
}
