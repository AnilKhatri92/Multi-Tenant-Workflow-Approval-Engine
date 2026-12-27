package com.flowforge.auth;

import com.flowforge.tenant.TenantScopedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.util.UUID;

/**
 * Stores tenant-scoped identity and password verifier data for authentication.
 */
@Entity
@Table(name = "users")
@IdClass(User.Key.class)
class User extends TenantScopedEntity {
    @Id
    UUID id;

    @Column(nullable = false, length = 320)
    String email;

    @Column(name = "password_hash", nullable = false, length = 255)
    String passwordHash;

    @Column(name = "display_name", nullable = false, length = 160)
    String displayName;

    @Column(nullable = false)
    boolean enabled;

    protected User() {}

    /**
     * Composite identity of a user.
     *
     * @param tenantId tenant key component
     * @param id user key component
     */
    record Key(UUID tenantId, UUID id) implements Serializable {}
}
