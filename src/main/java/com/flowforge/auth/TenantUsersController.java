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

@RestController
@RequestMapping("/api/v1/users")
@SecurityRequirement(name = "bearerAuth")
class TenantUsersController {
    private final TenantUserAdmin users;

    TenantUsersController(TenantUserAdmin users) {
        this.users = users;
    }

    @PostMapping
    ResponseEntity<TenantUserAdmin.View> create(@Valid @RequestBody TenantUserAdmin.NewUser data) {
        var user = users.create(data);
        return ResponseEntity.created(URI.create("/api/v1/users/" + user.id())).body(user);
    }

    @PutMapping("/{id}")
    TenantUserAdmin.View update(@PathVariable UUID id, @Valid @RequestBody TenantUserAdmin.UpdateUser data) {
        return users.update(id, data);
    }

    @GetMapping
    List<TenantUserAdmin.View> list(@RequestParam(defaultValue = "0") @Min(0) @Max(10_000_000) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return users.list(page, size);
    }

    @GetMapping("/{id}")
    TenantUserAdmin.View get(@PathVariable UUID id) {
        return users.get(id);
    }
}
