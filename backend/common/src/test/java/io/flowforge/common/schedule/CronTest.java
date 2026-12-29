package io.flowforge.common.schedule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;

class CronTest {

    private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

    @Test
    void followsTheLocalClockAcrossDaylightSaving() {
        Cron nine = new Cron("0 9 * * *", BERLIN);
        assertThat(nine.next(Instant.parse("2026-03-28T00:00:00Z"))).contains(Instant.parse("2026-03-28T08:00:00Z")); // UTC+1
        assertThat(nine.next(Instant.parse("2026-03-29T00:00:00Z"))).contains(Instant.parse("2026-03-29T07:00:00Z")); // UTC+2
    }

    @Test
    void theHourSkippedInSpringMovesToTheNextValidTime() {
        // 02:30 does not exist on 29 March 2026 in Berlin
        Instant next = new Cron("30 2 * * *", BERLIN).next(Instant.parse("2026-03-28T12:00:00Z")).orElseThrow();
        assertThat(next).isBetween(Instant.parse("2026-03-29T01:00:00Z"), Instant.parse("2026-03-30T00:30:00Z"));
    }

    @Test
    void nextIsStrictlyLater() {
        Cron cron = new Cron("*/5 * * * *", ZoneId.of("UTC"));
        assertThat(cron.next(Instant.parse("2026-01-01T00:05:00Z"))).contains(Instant.parse("2026-01-01T00:10:00Z"));
    }

    @Test
    void rejectsMalformedAndDetectsImpossibleDates() {
        assertThatThrownBy(() -> new Cron("* * * * * *", BERLIN)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Cron("61 * * * *", BERLIN)).isInstanceOf(IllegalArgumentException.class);
        assertThat(new Cron("0 0 30 2 *", BERLIN).next(Instant.now())).isEmpty();
    }
}
