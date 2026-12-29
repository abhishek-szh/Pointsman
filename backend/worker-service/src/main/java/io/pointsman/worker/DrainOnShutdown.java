package io.pointsman.worker;

import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/** Has the highest phase and is therefore stopped before anything else. */
@Component
class DrainOnShutdown implements SmartLifecycle {

    private final WorkerRegistry registry;
    private volatile boolean running;

    DrainOnShutdown(WorkerRegistry registry) {
        this.registry = registry;
    }

    @Override
    public void start() {
        running = true;
    }

    @Override
    public void stop() {
        registry.drain();
        running = false;
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}
