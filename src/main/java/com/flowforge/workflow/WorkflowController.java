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

@RestController
@RequestMapping("/api/v1/workflows")
@PreAuthorize("hasRole('TENANT_ADMIN')")
@SecurityRequirement(name = "bearerAuth")
class WorkflowController {
    private final WorkflowService workflows;

    WorkflowController(WorkflowService workflows) {
        this.workflows = workflows;
    }

    @PostMapping
    ResponseEntity<WorkflowDtos.WorkflowView> create(@Valid @RequestBody WorkflowDtos.CreateWorkflow input,
            @AuthenticationPrincipal Jwt principal) {
        return created(workflows.create(input, UUID.fromString(principal.getSubject())));
    }

    @PutMapping("/{id}")
    WorkflowDtos.WorkflowView update(@PathVariable UUID id, @Valid @RequestBody WorkflowDtos.DraftInput input) {
        return workflows.update(id, input);
    }

    @PostMapping("/{id}/versions")
    ResponseEntity<WorkflowDtos.WorkflowView> version(@PathVariable UUID id, @AuthenticationPrincipal Jwt principal) {
        return created(workflows.version(id, UUID.fromString(principal.getSubject())));
    }

    @PostMapping("/{id}/publish")
    WorkflowDtos.WorkflowView publish(@PathVariable UUID id) {
        return workflows.publish(id);
    }

    @GetMapping("/{id}")
    WorkflowDtos.WorkflowView get(@PathVariable UUID id) {
        return workflows.get(id);
    }

    @GetMapping
    WorkflowDtos.WorkflowPage list(@RequestParam(defaultValue = "0") @Min(0) @Max(10_000_000) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return workflows.list(page, size);
    }

    private ResponseEntity<WorkflowDtos.WorkflowView> created(WorkflowDtos.WorkflowView definition) {
        return ResponseEntity.created(URI.create("/api/v1/workflows/" + definition.id())).body(definition);
    }
}
