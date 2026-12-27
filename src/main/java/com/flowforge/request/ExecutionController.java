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

/**
 * Exposes tenant-scoped request and task operations. All require a bearer token;
 * role enforcement returns HTTP 403 for authenticated callers lacking permission.
 */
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

    /**
     * Creates an employee's draft or replays its creation. HTTP 400 indicates invalid input or key,
     * 404 a hidden definition, and 409 an unpublished definition or conflicting keyed request.
     *
     * @param input definition version and request data
     * @param key required Idempotency-Key
     * @param auth verified bearer principal
     * @param request servlet request supplying the audit IP
     * @param response servlet response receiving the replay trace header
     * @return HTTP 201 with the draft and Location header
     */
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

    /**
     * Submits an employee's owned draft and runs initial routing. Hidden requests yield HTTP 404;
     * invalid transitions yield HTTP 409.
     *
     * @param id instance ID
     * @param auth verified bearer principal
     * @param request servlet request supplying the audit IP
     * @return HTTP 200 with the routed instance
     */
    @PostMapping("/instances/{id}/submit")
    ExecutionDtos.InstanceView submit(@PathVariable UUID id, JwtAuthenticationToken auth, HttpServletRequest request) {
        return service.submit(id, actor(auth, request));
    }

    /**
     * Cancels an employee's owned draft or submitted request. Hidden requests yield HTTP 404;
     * invalid transitions yield HTTP 409.
     *
     * @param id instance ID
     * @param auth verified bearer principal
     * @param request servlet request supplying the audit IP
     * @return HTTP 200 with the cancelled instance
     */
    @PostMapping("/instances/{id}/cancel")
    ExecutionDtos.InstanceView cancel(@PathVariable UUID id, JwtAuthenticationToken auth, HttpServletRequest request) {
        return service.cancel(id, actor(auth, request));
    }

    /**
     * Lists own requests for employees or tenant-wide requests for admins and auditors.
     * Invalid pagination returns HTTP 400.
     *
     * @param page zero-based page number
     * @param size page capacity
     * @param auth verified bearer principal
     * @return HTTP 200 with matching instances
     */
    @GetMapping("/instances")
    ExecutionDtos.PageView<ExecutionDtos.InstanceView> list(
            @RequestParam(defaultValue = "0") @Min(0) @Max(10_000_000) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size, JwtAuthenticationToken auth) {
        return service.list(userId(auth), canReadTenant(auth), page, size);
    }

    /**
     * Reads an owned instance for an employee, or any tenant instance for an admin or auditor.
     * An inaccessible instance returns HTTP 404.
     *
     * @param id instance ID
     * @param auth verified bearer principal
     * @return HTTP 200 with the instance
     */
    @GetMapping("/instances/{id}")
    ExecutionDtos.InstanceView get(@PathVariable UUID id, JwtAuthenticationToken auth) {
        return service.get(id, userId(auth), canReadTenant(auth));
    }

    /**
     * Reads task history with the same ownership and role rules as instance details.
     * An inaccessible instance returns HTTP 404.
     *
     * @param id instance ID
     * @param auth verified bearer principal
     * @return HTTP 200 with ordered task history
     */
    @GetMapping("/instances/{id}/tasks")
    List<ExecutionDtos.TaskView> history(@PathVariable UUID id, JwtAuthenticationToken auth) {
        return service.history(id, userId(auth), canReadTenant(auth));
    }

    /**
     * Lists an approver's assigned pending tasks. Invalid pagination returns HTTP 400.
     *
     * @param page zero-based page number
     * @param size page capacity
     * @param auth verified bearer principal
     * @return HTTP 200 with matching tasks
     */
    @GetMapping("/tasks/inbox")
    ExecutionDtos.PageView<ExecutionDtos.TaskView> inbox(
            @RequestParam(defaultValue = "0") @Min(0) @Max(10_000_000) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size, JwtAuthenticationToken auth) {
        return service.inbox(userId(auth), page, size);
    }

    /**
     * Reads a task and request for the assigned approver. A hidden or unassigned task returns HTTP 404.
     *
     * @param id task ID
     * @param auth verified bearer principal
     * @return HTTP 200 with task and instance details
     */
    @GetMapping("/tasks/{id}")
    ExecutionDtos.TaskDetail task(@PathVariable UUID id, JwtAuthenticationToken auth) {
        return service.taskDetail(id, userId(auth));
    }

    /**
     * Executes or replays an assigned approver's action. Invalid data or a missing or malformed key
     * returns HTTP 400, an inaccessible task returns HTTP 404, and stale actions or key conflicts return HTTP 409.
     *
     * @param id task ID
     * @param input command and expected task version
     * @param key required Idempotency-Key
     * @param auth verified bearer principal
     * @param request servlet request supplying the audit IP
     * @param response servlet response receiving the replay trace header
     * @return HTTP 200 with the resulting task
     */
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

    /**
     * Lets a tenant admin replace an overdue first attempt. HTTP 404 indicates a hidden task,
     * 409 an ineligible attempt, and 400 an ineligible alternate approver.
     *
     * @param id overdue task ID
     * @param auth verified bearer principal
     * @param request servlet request supplying the audit IP
     * @return HTTP 200 with the replacement task
     */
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
