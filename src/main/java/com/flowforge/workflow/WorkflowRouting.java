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

/**
 * Exposes tenant-scoped definition reads to the execution feature in its existing transaction.
 */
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

    /**
     * Verifies that a new instance can use the specified version.
     *
     * @param definitionId tenant-local definition version to check
     * @throws ResponseStatusException with HTTP 404 if not visible or 409 if not published
     * @throws org.springframework.transaction.IllegalTransactionStateException if no transaction is active
     */
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public void requirePublished(UUID definitionId) {
        var definition = definitions.findByTenantIdAndId(TenantContext.requireTenantId(), definitionId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Workflow version not found"));
        if (definition.getStatus() != WorkflowStatus.PUBLISHED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "New instances require a published workflow version");
        }
    }

    /**
     * Evaluates every ordered step, including nonmatches. It does not recheck publication
     * status, allowing existing instances to use a pinned version.
     *
     * @param definitionId pinned definition version
     * @param payload instance data used to evaluate conditions
     * @return the routing results in step order
     * @throws ResponseStatusException with HTTP 404 if the definition is not visible
     * @throws IllegalArgumentException if a stored condition is invalid
     * @throws org.springframework.transaction.IllegalTransactionStateException if no transaction is active
     */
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

    /**
     * Result of evaluating one configured step.
     *
     * @param id workflow step ID
     * @param approverId configured primary approver
     * @param slaHours SLA hours, or null if absent
     * @param escalationApproverId alternate approver ID, or null if absent
     * @param matches whether the step condition permits assignment
     */
    public record RoutingStep(UUID id, UUID approverId, Integer slaHours, UUID escalationApproverId,
            boolean matches) {}
}
