package io.flowforge.worker;

import java.time.Duration;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("flowforge.worker")
public record WorkerProperties(String name, int concurrency, Set<String> taskTypes, Duration heartbeat, Duration lease, Duration slotWait,
                               Duration timeoutGrace, Duration shutdownGrace, boolean httpAllowPrivateAddresses) {

    public WorkerProperties {
        if (concurrency < 1) {
            throw new IllegalArgumentException("concurrency must be at least 1");
        }
        if (lease.compareTo(heartbeat.multipliedBy(3)) < 0) {
            throw new IllegalArgumentException("lease must be at least three heartbeats long");
        }
        taskTypes = taskTypes == null ? Set.of() : taskTypes;
    }
}
