package com.flowforge.tenant;

import jakarta.persistence.Column;
import jakarta.persistence.Id;
import jakarta.persistence.MappedSuperclass;
import java.util.UUID;
import org.hibernate.annotations.Filter;
import org.hibernate.annotations.FilterDef;
import org.hibernate.annotations.ParamDef;

@MappedSuperclass
@FilterDef(name = TenantScopedEntity.FILTER, parameters = @ParamDef(name = "tenantId", type = UUID.class),
        applyToLoadByKey = true)
@Filter(name = TenantScopedEntity.FILTER, condition = "tenant_id = :tenantId")
public abstract class TenantScopedEntity {
    public static final String FILTER = "tenantScope";

    @Id
    @Column(name = "tenant_id", nullable = false, updatable = false)
    protected UUID tenantId;
}
