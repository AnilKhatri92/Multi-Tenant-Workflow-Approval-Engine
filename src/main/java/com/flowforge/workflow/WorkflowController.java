package com.flowforge.workflow;

import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Exposes workflow definition management. Requests require a bearer token and the
 * {@code TENANT_ADMIN} role; other authenticated roles receive HTTP 403.
 */
@RestController
@RequestMapping("/api/v1/workflows")
@PreAuthorize("hasRole('TENANT_ADMIN')")
@SecurityRequirement(name = "bearerAuth")
class WorkflowController {
    private final WorkflowService workflows;

    WorkflowController(WorkflowService workflows) {
        this.workflows = workflows;
    }

    /**
     * Creates version one. Invalid data yields HTTP 400; a duplicate workflow key yields HTTP 409.
     *
     * @param input new key and initial draft
     * @param principal verified JWT identifying the creator
     * @return HTTP 201 with the draft and Location header
     */
    @PostMapping
    ResponseEntity<WorkflowDtos.WorkflowView> create(@Valid @RequestBody WorkflowDtos.CreateWorkflow input,
            @AuthenticationPrincipal Jwt principal) {
        return created(workflows.create(input, UUID.fromString(principal.getSubject())));
    }

    /**
     * Replaces draft content. Invalid input yields HTTP 400, hidden versions HTTP 404,
     * and non-draft versions HTTP 409.
     *
     * @param id draft version ID
     * @param input replacement content
     * @return HTTP 200 with the updated draft
     */
    @PutMapping("/{id}")
    WorkflowDtos.WorkflowView update(@PathVariable UUID id, @Valid @RequestBody WorkflowDtos.DraftInput input) {
        return workflows.update(id, input);
    }

    /**
     * Clones a version as the next draft. A hidden source yields HTTP 404 and version-number
     * exhaustion yields HTTP 409.
     *
     * @param id source version ID
     * @param principal verified JWT identifying the creator
     * @return HTTP 201 with the draft and Location header
     */
    @PostMapping("/{id}/versions")
    ResponseEntity<WorkflowDtos.WorkflowView> version(@PathVariable UUID id, @AuthenticationPrincipal Jwt principal) {
        return created(workflows.version(id, UUID.fromString(principal.getSubject())));
    }

    /**
     * Publishes a draft, archiving its predecessor. Invalid steps yield HTTP 400, hidden versions
     * HTTP 404, and invalid draft state or version ordering HTTP 409.
     *
     * @param id draft version ID
     * @return HTTP 200 with the published version
     */
    @PostMapping("/{id}/publish")
    WorkflowDtos.WorkflowView publish(@PathVariable UUID id) {
        return workflows.publish(id);
    }

    /**
     * Reads a definition version and its ordered steps. An inaccessible version yields HTTP 404.
     *
     * @param id definition version ID
     * @return HTTP 200 with the definition
     */
    @GetMapping("/{id}")
    WorkflowDtos.WorkflowView get(@PathVariable UUID id) {
        return workflows.get(id);
    }

    /**
     * Lists versions in the active tenant; invalid pagination yields HTTP 400.
     *
     * @param page zero-based page number
     * @param size page capacity
     * @return HTTP 200 with a page of definition versions
     */
    @GetMapping
    WorkflowDtos.WorkflowPage list(@RequestParam(defaultValue = "0") @Min(0) @Max(10_000_000) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return workflows.list(page, size);
    }

    private ResponseEntity<WorkflowDtos.WorkflowView> created(WorkflowDtos.WorkflowView definition) {
        return ResponseEntity.created(URI.create("/api/v1/workflows/" + definition.id())).body(definition);
    }
}
