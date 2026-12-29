package io.flowforge.controlplane.queue;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

interface RetryPolicyRepository extends JpaRepository<RetryPolicy, UUID> {

    Optional<RetryPolicy> findByIdAndOrganizationId(UUID id, UUID organizationId);

    List<RetryPolicy> findByOrganizationIdOrderByName(UUID organizationId);
}
