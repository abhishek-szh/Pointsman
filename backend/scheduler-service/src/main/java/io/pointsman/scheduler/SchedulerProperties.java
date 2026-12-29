package io.pointsman.scheduler;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("pointsman.scheduler")
public record SchedulerProperties(double prefetchFactor, Duration workerTimeout, Duration queuedTimeout,
                                  Duration reconcileAfter, Duration recoveryInterval) {

    public SchedulerProperties {
        if (prefetchFactor < 1) {
            throw new IllegalArgumentException("prefetch-factor must be at least 1, otherwise workers stay partly idle");
        }
    }
}
