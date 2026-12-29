package io.flowforge.controlplane.audit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.flowforge.controlplane.security.CurrentUser;
import io.flowforge.controlplane.web.PageResponse;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Records who did what, in the same transaction as the action itself. */
@Service
public class AuditService {

    public record Entry(UUID id, String userEmail, String action, String resourceType, String resourceId, JsonNode details, Instant createdAt) {
    }

    private final EntityManager entities;
    private final AuditRepository repository;
    private final ObjectMapper mapper;

    AuditService(EntityManager entities, AuditRepository repository, ObjectMapper mapper) {
        this.entities = entities;
        this.repository = repository;
        this.mapper = mapper;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void record(CurrentUser user, String action, String resourceType, Object resourceId, Map<String, ?> details) {
        record(user.organizationId(), user.userId(), action, resourceType, resourceId, details);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void record(UUID organizationId, UUID userId, String action, String resourceType, Object resourceId, Map<String, ?> details) {
        entities.persist(new AuditEvent(organizationId, userId, action, resourceType, String.valueOf(resourceId), mapper.valueToTree(details)));
    }

    @PreAuthorize("hasRole('ORGANIZATION_ADMIN')")
    @Transactional(readOnly = true)
    public PageResponse<Entry> search(CurrentUser user, String action, Pageable page) {
        return PageResponse.of(repository.search(user.organizationId(), action == null ? "" : action, page));
    }
}
