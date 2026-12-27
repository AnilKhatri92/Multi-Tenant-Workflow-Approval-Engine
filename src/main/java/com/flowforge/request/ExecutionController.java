package com.flowforge.request;

import com.flowforge.audit.AuditWriter.Actor;
import com.flowforge.common.IdempotencyInterceptor;
import com.flowforge.common.IdempotentWrite;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
@SecurityRequirement(name = "bearerAuth")
class ExecutionController {
    private final ExecutionService service;
    private final IdempotentWrite idempotency;

    ExecutionController(ExecutionService service, IdempotentWrite idempotency) {
        this.service = service;
        this.idempotency = idempotency;
    }

    @PostMapping("/instances")
    @ApiResponse(responseCode = "201", description = "Draft created",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = ExecutionDtos.InstanceView.class)))
    @PreAuthorize("hasRole('EMPLOYEE')")
    @IdempotencyInterceptor.Required
    ResponseEntity<byte[]> create(@Valid @RequestBody ExecutionDtos.CreateInstance input,
            @RequestHeader(IdempotencyInterceptor.HEADER) String key,
            JwtAuthenticationToken auth, HttpServletRequest request, HttpServletResponse response) {
        Actor actor = actor(auth, request);
        return idempotency.execute("POST /api/v1/instances", actor.id(), key, input, response, () -> {
            var instance = service.create(input, actor);
            return ResponseEntity.created(URI.create("/api/v1/instances/" + instance.id())).body(instance);
        });
    }

    @PostMapping("/instances/{id}/submit")
    ExecutionDtos.InstanceView submit(@PathVariable UUID id, JwtAuthenticationToken auth, HttpServletRequest request) {
        return service.submit(id, actor(auth, request));
    }

    @PostMapping("/instances/{id}/cancel")
    ExecutionDtos.InstanceView cancel(@PathVariable UUID id, JwtAuthenticationToken auth, HttpServletRequest request) {
        return service.cancel(id, actor(auth, request));
    }

    @GetMapping("/instances")
    ExecutionDtos.PageView<ExecutionDtos.InstanceView> list(
            @RequestParam(defaultValue = "0") @Min(0) @Max(10_000_000) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size, JwtAuthenticationToken auth) {
        return service.list(userId(auth), canReadTenant(auth), page, size);
    }

    @GetMapping("/instances/{id}")
    ExecutionDtos.InstanceView get(@PathVariable UUID id, JwtAuthenticationToken auth) {
        return service.get(id, userId(auth), canReadTenant(auth));
    }

    @GetMapping("/instances/{id}/tasks")
    List<ExecutionDtos.TaskView> history(@PathVariable UUID id, JwtAuthenticationToken auth) {
        return service.history(id, userId(auth), canReadTenant(auth));
    }

    @GetMapping("/tasks/inbox")
    ExecutionDtos.PageView<ExecutionDtos.TaskView> inbox(
            @RequestParam(defaultValue = "0") @Min(0) @Max(10_000_000) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size, JwtAuthenticationToken auth) {
        return service.inbox(userId(auth), page, size);
    }

    @GetMapping("/tasks/{id}")
    ExecutionDtos.TaskDetail task(@PathVariable UUID id, JwtAuthenticationToken auth) {
        return service.taskDetail(id, userId(auth));
    }

    @PostMapping("/tasks/{id}/action")
    @ApiResponse(responseCode = "200", description = "Task action accepted",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = ExecutionDtos.TaskView.class)))
    @PreAuthorize("hasRole('APPROVER')")
    @IdempotencyInterceptor.Required
    ResponseEntity<byte[]> act(@PathVariable UUID id, @Valid @RequestBody ExecutionDtos.TaskAction input,
            @RequestHeader(IdempotencyInterceptor.HEADER) String key,
            JwtAuthenticationToken auth, HttpServletRequest request, HttpServletResponse response) {
        Actor actor = actor(auth, request);
        return idempotency.execute("POST /api/v1/tasks/" + id + "/action", actor.id(), key, input, response,
                () -> ResponseEntity.ok(service.act(id, input, actor)));
    }

    @PostMapping("/tasks/{id}/escalate")
    ExecutionDtos.TaskView escalate(@PathVariable UUID id, JwtAuthenticationToken auth, HttpServletRequest request) {
        return service.escalate(id, actor(auth, request));
    }

    private Actor actor(JwtAuthenticationToken auth, HttpServletRequest request) {
        return new Actor(userId(auth), request.getRemoteAddr());
    }

    private UUID userId(JwtAuthenticationToken auth) {
        return UUID.fromString(auth.getToken().getSubject());
    }

    private boolean canReadTenant(JwtAuthenticationToken auth) {
        return auth.getAuthorities().stream().anyMatch(authority ->
                "ROLE_TENANT_ADMIN".equals(authority.getAuthority()) || "ROLE_AUDITOR".equals(authority.getAuthority()));
    }
}
