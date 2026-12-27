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

    WorkflowRouting(WorkflowDefinitionRepository definitions, WorkflowStepRepository steps) {
        this.definitions = definitions;
        this.steps = steps;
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
        return steps.findByTenantIdAndWorkflowDefinitionIdOrderByStepOrder(TenantContext.requireTenantId(), definitionId)
                .stream().map(step -> new RoutingStep(step.getId(), step.getApproverId(), step.getSlaHours(),
                        step.getEscalationApproverId(), WorkflowCondition.matches(step.getCondition(), payload)))
                .toList();
    }

    public record RoutingStep(UUID id, UUID approverId, Integer slaHours, UUID escalationApproverId,
            boolean matches) {}
}
