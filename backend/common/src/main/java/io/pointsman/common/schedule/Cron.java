package io.pointsman.common.schedule;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Optional;
import org.springframework.scheduling.support.CronExpression;

/** Standard five-field cron evaluated on the wall clock of a time zone, including daylight saving changes. */
public record Cron(String expression, ZoneId zone) {

    /** @throws IllegalArgumentException if the expression is not a valid five-field cron */
    public Cron {
        if (expression.trim().split("\\s+").length != 5) {
            throw new IllegalArgumentException("Cron needs five fields: minute hour day month weekday");
        }
        CronExpression.parse("0 " + expression.trim());
    }

    /** First planned time strictly after {@code after}; empty if there is none, e.g. for 30 February. */
    public Optional<Instant> next(Instant after) {
        ZonedDateTime next = CronExpression.parse("0 " + expression.trim()).next(after.atZone(zone));
        return Optional.ofNullable(next).map(ZonedDateTime::toInstant);
    }
}
