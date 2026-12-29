package io.flowforge.controlplane;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class TenancyIT extends ApiTest {

    private static final String JOB = "{\"taskType\":\"echo\",\"payload\":{\"secret\":\"tenant-a\"}}";
    private static final String WORKFLOW = """
            {"name":"wf","graph":{"nodes":[{"key":"a","name":"A","type":"TASK","taskType":"echo"}],"edges":[]}}""";
    private static final String QUEUE = "{\"name\":\"q\",\"maxDepth\":10,\"paused\":false}";
    private static final String POLICY = """
            {"name":"p","maxAttempts":2,"initialDelayMs":0,"multiplier":1,"maxDelayMs":0,"deadLetter":true}""";

    @Test
    void foreignResourcesDoNotExist() throws Exception {
        Account a = register();
        Account b = register();
        UUID job = call("POST", "/jobs", a.token(), JOB).id();
        UUID workflow = call("POST", "/workflows", a.token(), WORKFLOW).id();
        call("POST", "/workflows/" + workflow + "/activate", a.token(), null);
        UUID run = call("POST", "/workflows/" + workflow + "/runs", a.token(), null).id();
        UUID queue = call("POST", "/queues", a.token(), QUEUE).id();
        UUID policy = call("POST", "/retry-policies", a.token(), POLICY).id();
        UUID schedule = call("POST", "/schedules", a.token(), "{\"name\":\"s\",\"taskType\":\"echo\",\"cron\":\"0 3 * * *\",\"enabled\":true}").id();

        for (String[] c : List.of(
                new String[] {"GET", "/jobs/" + job, null}, new String[] {"GET", "/jobs/" + job + "/logs", null},
                new String[] {"POST", "/jobs/" + job + "/cancel", null}, new String[] {"POST", "/jobs/" + job + "/replay", null},
                new String[] {"GET", "/workflows/" + workflow, null}, new String[] {"GET", "/workflows/" + workflow + "/versions", null},
                new String[] {"PUT", "/workflows/" + workflow, WORKFLOW}, new String[] {"POST", "/workflows/" + workflow + "/activate", null},
                new String[] {"POST", "/workflows/" + workflow + "/pause", null}, new String[] {"POST", "/workflows/" + workflow + "/cancel", null},
                new String[] {"POST", "/workflows/" + workflow + "/runs", null},
                new String[] {"GET", "/runs/" + run, null}, new String[] {"POST", "/runs/" + run + "/cancel", null},
                new String[] {"PUT", "/queues/" + queue, QUEUE}, new String[] {"DELETE", "/queues/" + queue, null},
                new String[] {"PUT", "/retry-policies/" + policy, POLICY}, new String[] {"DELETE", "/retry-policies/" + policy, null},
                new String[] {"DELETE", "/schedules/" + schedule, null}, new String[] {"DELETE", "/organization/members/" + a.userId(), null})) {
            assertThat(call(c[0], c[1], b.token(), c[2]).status()).as(c[0] + " " + c[1]).isEqualTo(404);
        }
        assertThat(call("GET", "/jobs", b.token(), null).body().get("total").asInt()).isZero();
        assertThat(call("GET", "/dashboard/overview", b.token(), null).body().get("total").asInt()).isZero();
        assertThat(call("GET", "/jobs", a.token(), null).body().get("total").asInt()).isEqualTo(2);
        assertThat(call("GET", "/audit-events", b.token(), null).body().toString()).doesNotContain(job.toString(), workflow.toString());
    }

    @Test
    void referencesToForeignQueuesPoliciesAndWorkflowsAreRefused() throws Exception {
        Account a = register();
        Account b = register();
        UUID queue = call("POST", "/queues", a.token(), QUEUE).id();
        UUID policy = call("POST", "/retry-policies", a.token(), POLICY).id();
        UUID workflow = call("POST", "/workflows", a.token(), WORKFLOW).id();

        assertThat(call("POST", "/jobs", b.token(), "{\"taskType\":\"echo\",\"queueId\":\"%s\"}".formatted(queue)).status()).isEqualTo(422);
        assertThat(call("POST", "/jobs", b.token(), "{\"taskType\":\"echo\",\"retryPolicyId\":\"%s\"}".formatted(policy)).status()).isEqualTo(404);
        for (String reference : List.of("\"queueId\":\"" + queue + "\"", "\"retryPolicyId\":\"" + policy + "\"")) {
            String body = WORKFLOW.replace("\"taskType\":\"echo\"", "\"taskType\":\"echo\"," + reference);
            assertThat(call("POST", "/workflows", b.token(), body).status()).as(reference).isEqualTo(422);
        }
        assertThat(call("POST", "/schedules", b.token(),
                "{\"name\":\"s\",\"workflowId\":\"%s\",\"cron\":\"0 3 * * *\",\"enabled\":true}".formatted(workflow)).status()).isEqualTo(422);
    }

    @Test
    void nobodyEntersAnOrganizationWithoutMembership() throws Exception {
        Account a = register();
        assertThat(call("POST", "/auth/switch-organization", register().token(),
                "{\"organizationId\":\"%s\"}".formatted(a.organizationId())).status()).isEqualTo(404);
    }

    @Test
    void rolesLimitWhatMembersCanDo() throws Exception {
        Account admin = register();
        String viewer = member(admin, "VIEWER").token();
        String developer = member(admin, "DEVELOPER").token();

        assertThat(call("GET", "/jobs", viewer, null).status()).isEqualTo(200);
        assertThat(call("POST", "/jobs", viewer, JOB).status()).isEqualTo(403);
        assertThat(call("POST", "/workflows", viewer, WORKFLOW).status()).isEqualTo(403);
        assertThat(call("POST", "/jobs", developer, JOB).status()).isEqualTo(201);
        assertThat(call("POST", "/queues", developer, QUEUE).status()).isEqualTo(403);
        assertThat(call("GET", "/audit-events", developer, null).status()).isEqualTo(403);
        assertThat(call("POST", "/organization/members", developer, "{\"email\":\"x@example.com\",\"role\":\"VIEWER\"}").status()).isEqualTo(403);
        assertThat(call("PUT", "/users/" + admin.userId() + "/enabled", admin.token(), "{\"enabled\":false}").status()).as("platform role").isEqualTo(403);
        assertThat(call("POST", "/organization/members", admin.token(), "{\"email\":\"x@example.com\",\"role\":\"SUPER_ADMIN\"}").status()).isEqualTo(422);
    }

    @Test
    void demotionTakesEffectImmediatelyAndTheLastAdminStays() throws Exception {
        Account admin = register();
        Account second = member(admin, "ORGANIZATION_ADMIN");
        assertThat(call("PUT", "/organization/members/" + second.userId(), admin.token(), "{\"role\":\"VIEWER\"}").status()).isEqualTo(200);
        assertThat(call("GET", "/audit-events", second.token(), null).status()).as("old token carries the old role").isEqualTo(401);
        assertThat(call("PUT", "/organization/members/" + admin.userId(), admin.token(), "{\"role\":\"VIEWER\"}").status()).isEqualTo(409);
        assertThat(call("DELETE", "/organization/members/" + admin.userId(), admin.token(), null).status()).isEqualTo(409);
    }

    @Test
    void changesAreAudited() throws Exception {
        Account admin = register();
        UUID workflow = call("POST", "/workflows", admin.token(), WORKFLOW).id();
        var items = call("GET", "/audit-events", admin.token(), null).body().get("items");
        assertThat(items.findValuesAsText("action")).contains("WORKFLOW_CREATED", "ORGANIZATION_CREATED");
        assertThat(items.get(0).get("resourceId").asText()).isEqualTo(workflow.toString());
        assertThat(items.get(0).get("userEmail").asText()).isEqualTo(admin.email());
    }
}
