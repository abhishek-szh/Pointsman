package io.flowforge.controlplane.organization;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;

@Entity
@Table(name = "users")
public class User {

    @Id
    private UUID id;
    private String email;
    private String displayName;
    private String passwordHash;
    private boolean superAdmin;
    private boolean enabled;
    private Instant createdAt;

    protected User() {
    }

    public User(String email, String displayName, String passwordHash, boolean superAdmin) {
        this.id = UUID.randomUUID();
        this.email = normalize(email);
        this.displayName = displayName;
        this.passwordHash = passwordHash;
        this.superAdmin = superAdmin;
        this.enabled = true;
        this.createdAt = Instant.now();
    }

    public static String normalize(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }

    void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public UUID getId() {
        return id;
    }

    public String getEmail() {
        return email;
    }

    public String getDisplayName() {
        return displayName;
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    public boolean isSuperAdmin() {
        return superAdmin;
    }

    public boolean isEnabled() {
        return enabled;
    }
}
