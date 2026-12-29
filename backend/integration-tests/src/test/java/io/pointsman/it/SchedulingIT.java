package io.pointsman.it;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

class SchedulingIT {

    private static final JdbcClient DB = Platform.JDBC;
    private final Tenant tenant = new Tenant();

    private static List<String> firesOf(UUID schedule) {
        return DB.sql("SELECT idempotency_key FROM jobs WHERE idempotency_key LIKE ?").param("schedule:" + schedule + ":%").query(String.class).list();
    }

    private static Instant instant(String sql, UUID id) {
        return DB.sql(sql).param(id).query(Instant.class).single();
    }

    @Test
    void delayedJobsDoNotStartEarly() {
        Instant runAt = Instant.now().plusSeconds(3);
        UUID job = tenant.job("echo", "{}", ",\"runAt\":\"" + runAt + "\"");
        Tenant.awaitStatus(job, "SUCCEEDED");
        assertThat(instant("SELECT started_at FROM jobs WHERE id = ?", job)).isBetween(runAt, runAt.plusSeconds(5));
    }

    @Test
    void cronFiresOnTheMinute() {
        UUID schedule = tenant.schedule("{\"name\":\"every minute\",\"taskType\":\"echo\",\"cron\":\"* * * * *\",\"timezone\":\"Asia/Kolkata\",\"enabled\":true}");
        Instant planned = instant("SELECT next_fire_at FROM schedules WHERE id = ?", schedule);
        Tenant.await(Duration.ofSeconds(75), () -> assertThat(firesOf(schedule)).containsExactly("schedule:" + schedule + ":" + planned));
        assertThat(instant("SELECT next_fire_at FROM schedules WHERE id = ?", schedule)).isEqualTo(planned.plusSeconds(60));
    }

    @Test
    void twoSchedulersFireEachScheduleOnce() {
        List<UUID> schedules = IntStream.range(0, 100).mapToObj(i -> tenant.schedule(
                "{\"name\":\"s%d\",\"taskType\":\"echo\",\"cron\":\"0 0 1 1 *\",\"enabled\":true}".formatted(i))).toList();
        // all due at the same moment, with both schedulers polling
        DB.sql("UPDATE schedules SET next_fire_at = now() + interval '1 second' WHERE id IN (:ids)").param("ids", schedules).update();
        Tenant.await(Duration.ofSeconds(30), () -> assertThat(schedules).allSatisfy(s -> assertThat(firesOf(s)).hasSize(1)));
        assertThat(DB.sql("SELECT count(*) FROM schedules WHERE id IN (:ids) AND next_fire_at > now() AND last_fire_at IS NOT NULL")
                .param("ids", schedules).query(Integer.class).single()).isEqualTo(100);
    }

    @Test
    void oneShotSchedulesStartAWorkflowOnceAndSwitchThemselvesOff() {
        UUID workflow = tenant.workflow("{\"key\":\"a\",\"name\":\"a\",\"type\":\"TASK\",\"taskType\":\"echo\"}", "");
        UUID schedule = tenant.schedule("{\"name\":\"once\",\"workflowId\":\"%s\",\"payload\":{\"x\":1},\"runAt\":\"%s\",\"enabled\":true}"
                .formatted(workflow, Instant.now().plusSeconds(1)));
        Tenant.await(Duration.ofSeconds(20), () -> assertThat(tenant.ok("GET", "/runs?workflowId=" + workflow, null).get("items"))
                .singleElement().satisfies(r -> {
                    assertThat(r.get("status").asText()).isEqualTo("SUCCEEDED");
                    assertThat(r.get("triggerType").asText()).isEqualTo("SCHEDULE");
                }));
        assertThat(DB.sql("SELECT enabled FROM schedules WHERE id = ?").param(schedule).query(Boolean.class).single()).isFalse();
    }

    @Test
    void schedulesOfInactiveWorkflowsAreSkippedVisibly() {
        UUID workflow = tenant.workflow("{\"key\":\"a\",\"name\":\"a\",\"type\":\"TASK\",\"taskType\":\"echo\"}", "");
        tenant.ok("POST", "/workflows/" + workflow + "/pause", null);
        UUID schedule = tenant.schedule("{\"name\":\"paused\",\"workflowId\":\"%s\",\"cron\":\"0 0 1 1 *\",\"enabled\":true}".formatted(workflow));
        DB.sql("UPDATE schedules SET next_fire_at = now() WHERE id = ?").param(schedule).update();
        Tenant.await(Duration.ofSeconds(20), () -> assertThat(tenant.ok("GET", "/schedules", null).get(0).get("lastError").asText()).contains("not active"));
        assertThat(tenant.ok("GET", "/schedules", null).get(0).get("enabled").asBoolean()).as("tries again next time").isTrue();
    }
}
