package com.flowforge.workflow;

import com.flowforge.auth.ApproverDirectory;
import com.flowforge.tenant.TenantContext;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.web.server.ResponseStatusException;

/**
 * Manages tenant-admin definition changes. A transaction-scoped family lock serializes writes
 * for each workflow key; affected published snapshots are evicted after commit.
 */
@Service
@PreAuthorize("hasRole('TENANT_ADMIN')")
class WorkflowService {
    private final WorkflowDefinitionRepository definitions;
    private final WorkflowStepRepository steps;
    private final EntityManager entities;
    private final ApproverDirectory directory;
    private final WorkflowMapper mapper;
    private final PublishedWorkflowCache cache;
    private final ApplicationEventPublisher events;

    WorkflowService(WorkflowDefinitionRepository definitions, WorkflowStepRepository steps,
            EntityManager entities, ApproverDirectory directory, WorkflowMapper mapper,
            PublishedWorkflowCache cache, ApplicationEventPublisher events) {
        this.definitions = definitions;
        this.steps = steps;
        this.entities = entities;
        this.directory = directory;
        this.mapper = mapper;
        this.cache = cache;
        this.events = events;
    }

    /**
     * Creates version one under the family lock after checking the supplied steps.
     *
     * @param input workflow key and initial draft
     * @param actor creator's user ID
     * @return the initial draft
     * @throws ResponseStatusException with HTTP 409 if the family exists or 400 if the steps are invalid
     */
    @Transactional
    public WorkflowDtos.WorkflowView create(WorkflowDtos.CreateWorkflow input, UUID actor) {
        UUID tenantId = TenantContext.requireTenantId();
        definitions.lockWorkflowFamily(tenantId, input.workflowKey());
        if (definitions.findFirstByTenantIdAndWorkflowKeyOrderByVersionNumberDesc(tenantId, input.workflowKey())
                .isPresent()) {
            throw conflict("Workflow key already exists; create a new version instead");
        }
        validate(input.draft().steps(), false);
        return createDraft(tenantId, input.workflowKey(), 1, input.draft(), actor);
    }

    /**
     * Replaces a draft's editable fields and steps in one transaction.
     *
     * @param id draft version ID
     * @param input replacement content
     * @return the updated draft
     * @throws ResponseStatusException with HTTP 404 if hidden, 409 if not a draft, or 400 if the steps are invalid
     */
    @Transactional
    public WorkflowDtos.WorkflowView update(UUID id, WorkflowDtos.DraftInput input) {
        UUID tenantId = TenantContext.requireTenantId();
        WorkflowDefinition draft = lockAndLoad(tenantId, id);
        requireDraft(draft);
        validate(input.steps(), false);
        Instant now = Instant.now();
        draft.revise(input.name(), input.description(), now);
        steps.deleteDraftSteps(tenantId, id);
        return mapper.toView(draft, insertSteps(tenantId, id, input.steps(), now));
    }

    /**
     * Copies the selected version into the next draft without running publication validation.
     *
     * @param id source definition version ID
     * @param actor creator's user ID
     * @return the newly allocated draft
     * @throws ResponseStatusException with HTTP 404 if the source is hidden or 409 if version numbers are exhausted
     */
    @Transactional
    public WorkflowDtos.WorkflowView version(UUID id, UUID actor) {
        UUID tenantId = TenantContext.requireTenantId();
        WorkflowDefinition source = lockAndLoad(tenantId, id);
        int latest = definitions.findFirstByTenantIdAndWorkflowKeyOrderByVersionNumberDesc(tenantId, source.workflowKey)
                .orElseThrow().versionNumber;
        if (latest == Integer.MAX_VALUE) {
            throw conflict("No further versions can be allocated for this workflow");
        }
        var draft = new WorkflowDtos.DraftInput(source.name, source.description,
                loadSteps(tenantId, id).stream().map(mapper::toInput).toList());
        var created = createDraft(tenantId, source.workflowKey, latest + 1, draft, actor);
        events.publishEvent(new PublishedWorkflowCache.Changed(tenantId, source.id));
        events.publishEvent(new PublishedWorkflowCache.Changed(tenantId, created.id()));
        return created;
    }

    /**
     * Validates steps and approver eligibility, archives the previous active version,
     * and promotes the draft in the same transaction.
     *
     * @param id draft version ID
     * @return the published version
     * @throws ResponseStatusException with HTTP 404 if hidden, 409 for invalid state or version ordering, or 400 for invalid steps
     */
    @Transactional
    public WorkflowDtos.WorkflowView publish(UUID id) {
        UUID tenantId = TenantContext.requireTenantId();
        WorkflowDefinition draft = lockAndLoad(tenantId, id);
        requireDraft(draft);
        List<WorkflowStep> ordered = loadSteps(tenantId, id);
        validate(ordered.stream().map(mapper::toInput).toList(), true);
        Instant now = Instant.now();
        definitions.findByTenantIdAndWorkflowKeyAndStatus(tenantId, draft.workflowKey, WorkflowStatus.PUBLISHED)
                .ifPresent(active -> {
                    if (active.versionNumber > draft.versionNumber) {
                        throw conflict("A newer version is already published");
                    }
                    active.archive(now);
                    // Release the partial unique index entry before promoting the draft.
                    definitions.flush();
                    events.publishEvent(new PublishedWorkflowCache.Changed(tenantId, active.id));
                });
        draft.publish(now);
        events.publishEvent(new PublishedWorkflowCache.Changed(tenantId, draft.id));
        return mapper.toView(draft, ordered);
    }

    /**
     * Reads a definition and consults the published snapshot cache only after the database lookup.
     *
     * @param id definition version ID
     * @return the definition and ordered steps
     * @throws ResponseStatusException with HTTP 404 if the definition is not visible
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public WorkflowDtos.WorkflowView get(UUID id) {
        UUID tenantId = TenantContext.requireTenantId();
        var definition = load(tenantId, id);
        return cache.get(tenantId, definition, () -> mapper.toView(definition, loadSteps(tenantId, id)));
    }

    /**
     * Reads a page of tenant definitions and their steps in a repeatable-read transaction.
     *
     * @param page zero-based page number
     * @param size positive page capacity
     * @return matching definition versions
     * @throws IllegalArgumentException if page or size is invalid
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public WorkflowDtos.WorkflowPage list(int page, int size) {
        UUID tenantId = TenantContext.requireTenantId();
        var matching = definitions.findByTenantId(tenantId, PageRequest.of(page, size,
                Sort.by(Sort.Order.desc("createdAt"), Sort.Order.asc("id"))));
        List<UUID> ids = matching.getContent().stream().map(WorkflowDefinition::getId).toList();
        List<WorkflowStep> ordered = ids.isEmpty() ? List.of()
                : steps.findByTenantIdAndWorkflowDefinitionIdInOrderByStepOrder(tenantId, ids);
        var byDefinition = ordered.stream().collect(Collectors.groupingBy(WorkflowStep::getWorkflowDefinitionId));
        var items = matching.getContent().stream()
                .map(definition -> mapper.toView(definition, byDefinition.getOrDefault(definition.id, List.of())))
                .toList();
        return new WorkflowDtos.WorkflowPage(items, page, size, matching.getTotalElements(), matching.getTotalPages());
    }

    private WorkflowDtos.WorkflowView createDraft(UUID tenantId, String key, int version,
            WorkflowDtos.DraftInput input, UUID actor) {
        Instant now = Instant.now();
        var draft = new WorkflowDefinition(tenantId, key, version, actor, input.name(), input.description(), now);
        entities.persist(draft);
        return mapper.toView(draft, insertSteps(tenantId, draft.id, input.steps(), now));
    }

    private List<WorkflowStep> insertSteps(UUID tenantId, UUID id, List<WorkflowDtos.StepInput> inputs, Instant now) {
        return inputs.stream()
                .sorted(Comparator.comparingInt(WorkflowDtos.StepInput::stepOrder))
                .map(input -> {
                    var step = new WorkflowStep(tenantId, id, input, now);
                    entities.persist(step);
                    return step;
                }).toList();
    }

    private WorkflowDefinition lockAndLoad(UUID tenantId, UUID id) {
        // Load only the immutable key before locking, so no stale entity enters the persistence context.
        String key = definitions.findWorkflowKey(tenantId, id).orElseThrow(this::notFound);
        definitions.lockWorkflowFamily(tenantId, key);
        return load(tenantId, id);
    }

    private WorkflowDefinition load(UUID tenantId, UUID id) {
        return definitions.findByTenantIdAndId(tenantId, id).orElseThrow(this::notFound);
    }

    private List<WorkflowStep> loadSteps(UUID tenantId, UUID id) {
        return steps.findByTenantIdAndWorkflowDefinitionIdOrderByStepOrder(tenantId, id);
    }

    private void validate(List<WorkflowDtos.StepInput> inputs, boolean publishing) {
        var orders = new HashSet<Integer>();
        var approvers = new HashSet<UUID>();
        for (var input : inputs) {
            int order = input.stepOrder();
            if (order < 1 || !orders.add(order)) {
                throw invalid("Step orders must be positive and unique");
            }
            if (input.escalationApproverId() != null) {
                if (input.slaHours() == null || input.escalationApproverId().equals(input.approverId())) {
                    throw invalid("Step " + order + " requires an SLA and a different escalation approver");
                }
                approvers.add(input.escalationApproverId());
            }
            approvers.add(input.approverId());
            try {
                WorkflowCondition.validate(input.condition());
            } catch (IllegalArgumentException ex) {
                throw invalid("Step " + order + ": " + ex.getMessage());
            }
        }
        if (publishing && (orders.isEmpty() || orders.stream().anyMatch(order -> order > inputs.size()))) {
            throw invalid("A published workflow requires contiguous step orders starting at 1");
        }
        if (!directory.findEnabledApprovers(approvers).containsAll(approvers)) {
            throw invalid("All assigned users must be enabled approvers in this tenant");
        }
    }

    private void requireDraft(WorkflowDefinition definition) {
        if (definition.status != WorkflowStatus.DRAFT) {
            throw conflict("Only drafts can be changed or published");
        }
    }

    private ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Workflow version not found");
    }

    private ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }

    private ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
