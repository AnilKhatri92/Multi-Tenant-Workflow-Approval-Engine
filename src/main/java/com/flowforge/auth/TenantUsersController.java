package com.flowforge.auth;

import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Exposes user management under {@code /api/v1/users}. A bearer token is required;
 * the service enforces {@code TENANT_ADMIN}, with HTTP 403 for other roles.
 */
@RestController
@RequestMapping("/api/v1/users")
@SecurityRequirement(name = "bearerAuth")
class TenantUsersController {
    private final TenantUserAdmin users;

    TenantUsersController(TenantUserAdmin users) {
        this.users = users;
    }

    /**
     * Creates an enabled user. Invalid input returns HTTP 400, and duplicate email returns HTTP 409.
     *
     * @param data profile, initial password, and roles
     * @return HTTP 201 with the user and Location header
     */
    @PostMapping
    ResponseEntity<TenantUserAdmin.View> create(@Valid @RequestBody TenantUserAdmin.NewUser data) {
        var user = users.create(data);
        return ResponseEntity.created(URI.create("/api/v1/users/" + user.id())).body(user);
    }

    /**
     * Replaces profile and roles. Invalid input returns HTTP 400, a hidden ID returns HTTP 404,
     * and losing the last enabled administrator returns HTTP 409.
     *
     * @param id target user ID
     * @param data replacement fields
     * @return updated user in HTTP 200
     */
    @PutMapping("/{id}")
    TenantUserAdmin.View update(@PathVariable UUID id, @Valid @RequestBody TenantUserAdmin.UpdateUser data) {
        return users.update(id, data);
    }

    /**
     * Pages through active-tenant users; invalid pagination returns HTTP 400.
     *
     * @param page zero-based page number
     * @param size maximum items in the page
     * @return users in HTTP 200
     */
    @GetMapping
    List<TenantUserAdmin.View> list(@RequestParam(defaultValue = "0") @Min(0) @Max(10_000_000) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return users.list(page, size);
    }

    /**
     * Reads one tenant-local user; inaccessible IDs return HTTP 404.
     *
     * @param id user ID
     * @return the user in HTTP 200
     */
    @GetMapping("/{id}")
    TenantUserAdmin.View get(@PathVariable UUID id) {
        return users.get(id);
    }
}
