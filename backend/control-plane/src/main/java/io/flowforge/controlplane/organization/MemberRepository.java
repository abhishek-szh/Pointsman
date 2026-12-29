package io.flowforge.controlplane.organization;

import io.flowforge.controlplane.security.Role;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

public interface MemberRepository extends JpaRepository<OrganizationMember, UUID> {

    Optional<OrganizationMember> findByOrganizationIdAndUserId(UUID organizationId, UUID userId);

    @EntityGraph(attributePaths = "organization")
    List<OrganizationMember> findByUserIdOrderByCreatedAt(UUID userId);

    @EntityGraph(attributePaths = "user")
    List<OrganizationMember> findByOrganizationIdOrderByCreatedAt(UUID organizationId);

    long countByOrganizationIdAndRole(UUID organizationId, Role role);
}
