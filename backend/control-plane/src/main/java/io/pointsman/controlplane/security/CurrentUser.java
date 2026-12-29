package io.pointsman.controlplane.security;

import java.util.UUID;

/** The authenticated caller. Every tenant-scoped query takes its organization id from here, never from the request. */
public record CurrentUser(UUID userId, UUID organizationId, Role role, UUID sessionId) {
}
