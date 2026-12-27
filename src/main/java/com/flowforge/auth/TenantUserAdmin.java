package com.flowforge.auth;

import com.flowforge.tenant.TenantContext;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Manages tenant-local users and role assignments for tenant administrators.
 * Changes do not revoke previously issued tokens.
 */
@Service
@PreAuthorize("hasRole('TENANT_ADMIN')")
class TenantUserAdmin {
    private static final String SELECT_USER = """
            select u.id, u.email, u.display_name, u.enabled,
                array(select r.name from user_roles ur
                    join roles r on r.tenant_id = ur.tenant_id and r.id = ur.role_id
                    where ur.tenant_id = u.tenant_id and ur.user_id = u.id order by r.name) role_names
            from users u where u.tenant_id = ?
            """;
    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwords;

    TenantUserAdmin(JdbcTemplate jdbc, PasswordEncoder passwords) {
        this.jdbc = jdbc;
        this.passwords = passwords;
    }

    /**
     * Creates an enabled user and assigns roles within one transaction.
     *
     * @param input user data and initial roles
     * @return the stored user without credentials
     * @throws ResponseStatusException with HTTP 409 if the tenant already has the email
     * @throws IllegalStateException if a requested tenant role is not configured
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public View create(NewUser input) {
        UUID tenant = TenantContext.requireTenantId();
        UUID id = UUID.randomUUID();
        String email = input.email().toLowerCase(Locale.ROOT);
        int changed = jdbc.update("""
                insert into users (tenant_id, id, email, display_name, password_hash)
                values (?, ?, ?, ?, ?) on conflict (tenant_id, lower(email)) do nothing
                """, tenant, id, email, input.displayName().strip(), passwords.encode(input.password()));
        if (changed == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Email already belongs to this tenant");
        }
        assign(tenant, id, input.roles());
        return load(tenant, id);
    }

    /**
     * Replaces profile and role settings under a tenant-scoped transaction lock.
     * The last enabled administrator cannot lose access through this operation.
     *
     * @param id tenant-local user ID
     * @param input replacement fields
     * @return the updated user
     * @throws ResponseStatusException with HTTP 404 if not visible or 409 if the last enabled admin would be lost
     * @throws IllegalStateException if a requested tenant role is not configured
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public View update(UUID id, UpdateUser input) {
        UUID tenant = TenantContext.requireTenantId();
        jdbc.queryForObject("""
                select true from pg_catalog.pg_advisory_xact_lock(
                    pg_catalog.hashtextextended(concat('flowforge:user-admin:', cast(? as text)), 0))
                """, Boolean.class, tenant);
        View existing = load(tenant, id);
        if (existing.enabled() && existing.roles().contains(RoleName.TENANT_ADMIN)
                && (!input.enabled() || !input.roles().contains(RoleName.TENANT_ADMIN))) {
            Boolean replacement = jdbc.queryForObject("""
                    select exists (
                        select 1 from users u
                        join user_roles ur on ur.tenant_id = u.tenant_id and ur.user_id = u.id
                        join roles r on r.tenant_id = ur.tenant_id and r.id = ur.role_id
                        where u.tenant_id = ? and u.id <> ? and u.enabled and r.name = 'TENANT_ADMIN'
                    )
                    """, Boolean.class, tenant, id);
            if (!Boolean.TRUE.equals(replacement)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "The tenant must retain an enabled administrator");
            }
        }
        jdbc.update("""
                update users set display_name = ?, enabled = ?, updated_at = now()
                where tenant_id = ? and id = ?
                """, input.displayName().strip(), input.enabled(), tenant, id);
        jdbc.update("delete from user_roles where tenant_id = ? and user_id = ?", tenant, id);
        assign(tenant, id, input.roles());
        return load(tenant, id);
    }

    /**
     * Reads one user in the active tenant.
     *
     * @param id user ID
     * @return the user without credentials
     * @throws ResponseStatusException with HTTP 404 if the user is not visible
     */
    @Transactional(readOnly = true)
    public View get(UUID id) {
        return load(TenantContext.requireTenantId(), id);
    }

    /**
     * Lists tenant users ordered by normalized email and ID.
     *
     * @param page zero-based page number
     * @param size positive page capacity
     * @return users in the requested page
     * @throws IllegalArgumentException if page or size is invalid
     */
    @Transactional(readOnly = true)
    public List<View> list(int page, int size) {
        var paging = PageRequest.of(page, size);
        return jdbc.query(SELECT_USER + "order by lower(u.email), u.id limit ? offset ?",
                this::view, TenantContext.requireTenantId(), paging.getPageSize(), paging.getOffset());
    }

    private View load(UUID tenant, UUID id) {
        return jdbc.query(SELECT_USER + "and u.id = ?", this::view, tenant, id).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found"));
    }

    private View view(ResultSet row, int index) throws SQLException {
        var names = row.getArray("role_names");
        try {
            var roles = Arrays.stream((String[]) names.getArray()).map(RoleName::valueOf).toList();
            return new View(row.getObject("id", UUID.class), row.getString("email"),
                    row.getString("display_name"), row.getBoolean("enabled"), roles);
        } finally {
            names.free();
        }
    }

    private void assign(UUID tenant, UUID id, Set<RoleName> roles) {
        for (RoleName role : roles) {
            int assigned = jdbc.update("""
                    insert into user_roles (tenant_id, user_id, role_id)
                    select tenant_id, ?, id from roles where tenant_id = ? and name = ?
                    """, id, tenant, role.name());
            if (assigned != 1) {
                throw new IllegalStateException("Tenant role configuration is incomplete");
            }
        }
    }

    /**
     * Input for provisioning a user.
     *
     * @param email tenant-local email
     * @param displayName user display name
     * @param password initial password of 12 to 128 characters
     * @param roles nonempty initial set of tenant roles
     */
    record NewUser(@NotBlank @Email @Size(max = 320) String email,
            @NotBlank @Size(max = 160) String displayName,
            @NotBlank @Size(min = 12, max = 128) String password,
            @NotEmpty Set<@NotNull RoleName> roles) {}

    /**
     * Replacement settings for a tenant user.
     *
     * @param displayName replacement display name
     * @param enabled whether the user may sign in
     * @param roles nonempty replacement role set
     */
    record UpdateUser(@NotBlank @Size(max = 160) String displayName,
            @NotNull Boolean enabled, @NotEmpty Set<@NotNull RoleName> roles) {}

    /**
     * Tenant user response without credentials.
     *
     * @param id user ID
     * @param email stored email
     * @param displayName stored display name
     * @param enabled whether the account may sign in
     * @param roles assigned tenant roles
     */
    record View(UUID id, String email, String displayName, boolean enabled, List<RoleName> roles) {}
}
