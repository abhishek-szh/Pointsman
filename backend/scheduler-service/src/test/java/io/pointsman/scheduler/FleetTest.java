package io.pointsman.scheduler;

import static org.assertj.core.api.Assertions.assertThat;

import io.pointsman.scheduler.Fleet.Target;
import io.pointsman.scheduler.Fleet.Worker;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class FleetTest {

    private static final String TOPIC = "t";

    private static Worker worker(int slots, Map<String, List<Integer>> partitions, String... types) {
        return new Worker(UUID.randomUUID(), Set.of(types), slots, slots, partitions);
    }

    private static Worker worker(int slots, String... types) {
        return worker(slots, Map.of(TOPIC, List.of(7)), types);
    }

    @Test
    void prefersTheLowestRelativeLoad() {
        Worker small = worker(2, "a");
        Worker large = worker(10, "a");
        // 1 of 2 busy is more loaded than 3 of 10
        Fleet fleet = new Fleet(List.of(small, large), Map.of(small.id(), 1, large.id(), 3));
        assertThat(fleet.pick("a", TOPIC)).contains(new Target(large.id(), 7));
    }

    @Test
    void spreadsJobsAndStopsWhenEverybodyIsFull() {
        Worker one = worker(2, "a");
        Worker two = worker(2, "a");
        Fleet fleet = new Fleet(List.of(one, two), Map.of());
        var picked = java.util.stream.IntStream.range(0, 4).mapToObj(i -> fleet.pick("a", TOPIC).orElseThrow().workerId()).toList();
        assertThat(picked).containsExactlyInAnyOrder(one.id(), one.id(), two.id(), two.id());
        assertThat(fleet.pick("a", TOPIC)).isEmpty();
        assertThat(fleet.free()).isZero();
        assertThat(fleet.acceptedTypes()).isEmpty();
    }

    @Test
    void ignoresWorkersThatCannotRunTheTypeOrCannotBeReached() {
        Fleet fleet = new Fleet(List.of(worker(5, "b"), worker(5, Map.of("other", List.of(1)), "a")), Map.of());
        assertThat(fleet.pick("a", TOPIC)).isEmpty();
    }
}
