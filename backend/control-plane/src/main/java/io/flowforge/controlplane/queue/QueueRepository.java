package io.flowforge.controlplane.queue;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

interface QueueRepository extends JpaRepository<QueueEntity, UUID> {

    Optional<QueueEntity> findByIdAndOrganizationId(UUID id, UUID organizationId);
}
