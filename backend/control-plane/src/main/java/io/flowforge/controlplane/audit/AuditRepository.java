package io.flowforge.controlplane.audit;

import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

interface AuditRepository extends JpaRepository<AuditEvent, UUID> {

    @Query(value = """
            SELECT new io.flowforge.controlplane.audit.AuditService$Entry(a.id, u.email, a.action, a.resourceType, a.resourceId, a.details, a.createdAt)
            FROM AuditEvent a LEFT JOIN User u ON u.id = a.userId
            WHERE a.organizationId = :org AND (:action = '' OR a.action LIKE concat(:action, '%'))
            ORDER BY a.createdAt DESC""",
            countQuery = "SELECT count(a) FROM AuditEvent a WHERE a.organizationId = :org AND (:action = '' OR a.action LIKE concat(:action, '%'))")
    Page<AuditService.Entry> search(UUID org, String action, Pageable page);
}
