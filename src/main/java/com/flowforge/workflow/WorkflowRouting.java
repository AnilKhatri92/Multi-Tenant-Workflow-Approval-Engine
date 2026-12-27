package com.flowforge.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.flowforge.tenant.TenantContext;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** Public, tenant-scoped read contract for the execution feature. */
@Service
public class WorkflowRouting {
    private final WorkflowDefinitionRepository definitions;
    private final WorkflowStepRepository steps;
    private final PublishedWorkflowCache cache;
    private final WorkflowMapper mapper;

    WorkflowRouting(WorkflowDefinitionRepository definitions, WorkflowStepRepository steps,
            PublishedWorkflowCache cache, WorkflowMapper mapper) {
        this.definitions = definitions;
        this.steps = steps;
        this.cache = cache;
        this.mapper = mapper;
    }

    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public void requirePublished(UUID definitionId) {
        var definition = definitions.findByTenantIdAndId(TenantContext.requireTenantId(), definitionId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Workflow version not found"));
        if (definition.getStatus() != WorkflowStatus.PUBLISHED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "New instances require a published workflow version");
        }
    }

    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public List<RoutingStep> plan(UUID definitionId, JsonNode payload) {
        UUID tenantId = TenantContext.requireTenantId();
        var definition = definitions.findByTenantIdAndId(tenantId, definitionId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Workflow version not found"));
        var view = cache.get(tenantId, definition, () -> mapper.toView(definition,
                steps.findByTenantIdAndWorkflowDefinitionIdOrderByStepOrder(tenantId, definitionId)));
        return view.steps().stream()
                .map(step -> new RoutingStep(step.id(), step.approverId(), step.slaHours(),
                        step.escalationApproverId(), WorkflowCondition.matches(step.condition(), payload)))
                .toList();
    }

    public record RoutingStep(UUID id, UUID approverId, Integer slaHours, UUID escalationApproverId,
            boolean matches) {}
}
