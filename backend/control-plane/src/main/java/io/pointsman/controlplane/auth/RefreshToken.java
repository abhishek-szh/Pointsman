package io.pointsman.controlplane.auth;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** Only the SHA-256 of a token is stored; a leaked table does not contain usable tokens. */
@Entity
@Table(name = "refresh_tokens")
class RefreshToken {

    @Id
    UUID id;
    UUID familyId;
    UUID userId;
    UUID organizationId;
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(length = 64)
    String tokenHash;
    Instant createdAt;
    Instant expiresAt;
    Instant usedAt;
    Instant revokedAt;

    protected RefreshToken() {
    }

    RefreshToken(UUID familyId, UUID userId, UUID organizationId, String tokenHash, Instant expiresAt) {
        this.id = UUID.randomUUID();
        this.familyId = familyId;
        this.userId = userId;
        this.organizationId = organizationId;
        this.tokenHash = tokenHash;
        this.createdAt = Instant.now();
        this.expiresAt = expiresAt;
    }
}
