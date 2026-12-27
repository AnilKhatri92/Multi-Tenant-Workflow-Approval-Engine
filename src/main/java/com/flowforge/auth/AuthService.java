package com.flowforge.auth;

import com.flowforge.tenant.TenantContext;
import com.flowforge.tenant.TenantProvisioning;
import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class AuthService {
    private final JdbcTemplate jdbc;
    private final EntityManager entities;
    private final PasswordEncoder passwords;
    private final JwtTokenProvider tokens;
    private final TenantProvisioning provisioning;
    private final String dummyHash;

    AuthService(JdbcTemplate jdbc, EntityManager entities, PasswordEncoder passwords, JwtTokenProvider tokens,
            TenantProvisioning provisioning) {
        this.jdbc = jdbc;
        this.entities = entities;
        this.passwords = passwords;
        this.tokens = tokens;
        this.provisioning = provisioning;
        this.dummyHash = passwords.encode(UUID.randomUUID().toString());
    }

    @Transactional
    public JwtTokenProvider.TokenResponse register(AuthController.Registration registration) {
        UUID tenantId = TenantContext.requireTenantId();
        provisioning.create(registration.slug(), registration.tenantName());
        UUID userId = UUID.randomUUID();
        String email = normalizeEmail(registration.email());
        jdbc.update("""
                insert into users (tenant_id, id, email, password_hash, display_name) values (?, ?, ?, ?, ?)
                """, tenantId, userId, email, passwords.encode(registration.password()),
                registration.displayName().strip());

        for (RoleName role : RoleName.values()) {
            jdbc.update("insert into roles (tenant_id, name) values (?, ?)", tenantId, role.name());
        }
        jdbc.update("""
                insert into user_roles (tenant_id, user_id, role_id)
                select tenant_id, ?, id from roles where tenant_id = ? and name = ?
                """, userId, tenantId, RoleName.TENANT_ADMIN.name());
        return tokens.issue(tenantId, userId, email, List.of(RoleName.TENANT_ADMIN));
    }

    @Transactional(readOnly = true)
    public JwtTokenProvider.TokenResponse login(String email, String password) {
        UUID tenantId = TenantContext.requireTenantId();
        User user = entities.createQuery("""
                select u from User u where u.tenantId = :tenantId and lower(u.email) = :email
                """, User.class)
                .setParameter("tenantId", tenantId).setParameter("email", normalizeEmail(email))
                .getResultList().stream().findFirst().orElse(null);
        boolean matches = passwords.matches(password, user == null ? dummyHash : user.passwordHash);
        if (!matches || user == null || !user.enabled) {
            throw new InvalidCredentials();
        }
        List<RoleName> roles = jdbc.query("""
                select r.name from user_roles ur
                join roles r on r.tenant_id = ur.tenant_id and r.id = ur.role_id
                where ur.tenant_id = ? and ur.user_id = ? order by r.name
                """, (row, index) -> RoleName.valueOf(row.getString("name")), tenantId, user.id);
        if (roles.isEmpty()) {
            throw new InvalidCredentials();
        }
        return tokens.issue(tenantId, user.id, user.email, roles);
    }

    private String normalizeEmail(String email) {
        return email.toLowerCase(Locale.ROOT);
    }

    static final class InvalidCredentials extends RuntimeException {}
}
