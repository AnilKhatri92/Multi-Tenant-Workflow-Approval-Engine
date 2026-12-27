package com.flowforge.auth;

import com.flowforge.tenant.TenantContext;
import com.flowforge.tenant.TenantProvisioning.TenantSlugTakenException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/auth")
class AuthController {
    private final AuthService auth;

    AuthController(AuthService auth) {
        this.auth = auth;
    }

    @PostMapping("/register")
    @PreAuthorize("isAnonymous()")
    ResponseEntity<JwtTokenProvider.TokenResponse> register(@Valid @RequestBody Registration registration) {
        try {
            var token = TenantContext.withTenant(UUID.randomUUID(), () -> auth.register(registration));
            return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(token);
        } catch (TenantSlugTakenException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Tenant slug is already registered", ex);
        }
    }

    @PostMapping("/login")
    @PreAuthorize("isAnonymous()")
    ResponseEntity<JwtTokenProvider.TokenResponse> login(@Valid @RequestBody Login login) {
        try {
            var token = TenantContext.withTenant(login.tenantId(), () -> auth.login(login.email(), login.password()));
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(token);
        } catch (AuthService.InvalidCredentials ex) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid credentials", ex);
        }
    }

    record Registration(
            @NotBlank @Size(max = 63) @Pattern(regexp = "^[a-z0-9]+(-[a-z0-9]+)*$") String slug,
            @NotBlank @Size(max = 160) String tenantName,
            @NotBlank @Size(max = 160) String displayName,
            @NotBlank @Email @Size(max = 320) String email,
            @NotBlank @Size(min = 12, max = 128) String password) {}

    record Login(
            @NotNull UUID tenantId,
            @NotBlank @Email @Size(max = 320) String email,
            @NotBlank @Size(max = 128) String password) {}
}
