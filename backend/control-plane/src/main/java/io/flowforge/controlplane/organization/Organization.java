package io.flowforge.controlplane.organization;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "organizations")
public class Organization {

    @Id
    private UUID id;
    private String name;
    private String slug;
    private Instant createdAt;

    protected Organization() {
    }

    Organization(String name) {
        this.id = UUID.randomUUID();
        this.name = name;
        String base = name.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
        this.slug = (base.length() > 60 ? base.substring(0, 60) : base) + "-" + id.toString().substring(0, 8);
        this.createdAt = Instant.now();
    }

    void rename(String newName) {
        this.name = newName;
    }

    public UUID getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public String getSlug() {
        return slug;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
