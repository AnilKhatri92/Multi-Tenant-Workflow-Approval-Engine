package com.flowforge.tenant;

import jakarta.persistence.Column;
import jakarta.persistence.Id;
import jakarta.persistence.MappedSuperclass;
import java.util.UUID;
import org.hibernate.annotations.Filter;
import org.hibernate.annotations.FilterDef;
import org.hibernate.annotations.ParamDef;

/**
 * Defines the tenant component of composite entity keys and the Hibernate isolation filter.
 * The transaction configuration enables the filter, including for key-based loads;
 * PostgreSQL row-level security independently protects database access.
 */
@MappedSuperclass
@FilterDef(name = TenantScopedEntity.FILTER, parameters = @ParamDef(name = "tenantId", type = UUID.class),
        applyToLoadByKey = true)
@Filter(name = TenantScopedEntity.FILTER, condition = "tenant_id = :tenantId")
public abstract class TenantScopedEntity {
    /**
     * Name of the Hibernate filter bound to the active tenant when a transaction starts.
     */
    public static final String FILTER = "tenantScope";

    /**
     * Tenant key component mapped as non-null and not updatable through Hibernate.
     */
    @Id
    @Column(name = "tenant_id", nullable = false, updatable = false)
    protected UUID tenantId;
}
