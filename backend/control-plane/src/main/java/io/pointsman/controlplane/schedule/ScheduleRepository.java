package io.pointsman.controlplane.schedule;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

interface ScheduleRepository extends JpaRepository<ScheduleEntity, UUID> {

    List<ScheduleEntity> findByOrganizationIdOrderByName(UUID organizationId);

    /** Locked against the trigger, which moves next_fire_at. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<ScheduleEntity> findByIdAndOrganizationId(UUID id, UUID organizationId);
}
