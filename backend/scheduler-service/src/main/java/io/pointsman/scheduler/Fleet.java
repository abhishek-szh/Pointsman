package io.pointsman.scheduler;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Live workers during one dispatch round. Picks the least loaded worker that supports a task type, has room and
 * consumes at least one partition of the topic, and accounts for each pick.
 */
final class Fleet {

    /** @param room number of jobs that may be queued or running on the worker at once */
    record Worker(UUID id, Set<String> taskTypes, int maxConcurrency, int room, Map<String, List<Integer>> partitions) {
    }

    record Target(UUID workerId, int partition) {
    }

    private static final class Slot {
        private final Worker worker;
        private int inFlight;

        private Slot(Worker worker, int inFlight) {
            this.worker = worker;
            this.inFlight = inFlight;
        }

        private int free() {
            return Math.max(0, worker.room() - inFlight);
        }

        private double load() {
            return (double) inFlight / worker.maxConcurrency();
        }
    }

    private final List<Slot> slots;

    Fleet(Collection<Worker> workers, Map<UUID, Integer> inFlight) {
        this.slots = workers.stream().map(w -> new Slot(w, inFlight.getOrDefault(w.id(), 0))).toList();
    }

    int free() {
        return slots.stream().mapToInt(Slot::free).sum();
    }

    /** Task types some worker could accept right now. */
    Set<String> acceptedTypes() {
        Set<String> types = new TreeSet<>();
        slots.stream().filter(s -> s.free() > 0).forEach(s -> types.addAll(s.worker.taskTypes()));
        return types;
    }

    Optional<Target> pick(String taskType, String topic) {
        return slots.stream()
                .filter(s -> s.free() > 0 && s.worker.taskTypes().contains(taskType) && !partitions(s, topic).isEmpty())
                .min(Comparator.comparingDouble(Slot::load))
                .map(s -> {
                    s.inFlight++;
                    List<Integer> partitions = partitions(s, topic);
                    return new Target(s.worker.id(), partitions.get(ThreadLocalRandom.current().nextInt(partitions.size())));
                });
    }

    private static List<Integer> partitions(Slot slot, String topic) {
        return slot.worker.partitions().getOrDefault(topic, List.of());
    }
}
