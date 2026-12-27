package com.flowforge.request;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.flowforge.audit.AuditWriter;
import com.flowforge.audit.AuditWriter.Actor;
import com.flowforge.audit.AuditWriter.EntityType;
import com.flowforge.auth.ApproverDirectory;
import com.flowforge.notification.TaskNotification;
import com.flowforge.notification.TaskNotification.Type;
import com.flowforge.tenant.TenantContext;
import com.flowforge.workflow.WorkflowRouting;
import com.flowforge.workflow.WorkflowRouting.RoutingStep;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Coordinates request execution inside tenant-scoped transactions. Task changes, before/after
 * audit snapshots, and outbox writes commit or roll back together.
 */
@Service
class ExecutionService {
    private final InstanceRepository instances;
    private final TaskRepository tasks;
    private final WorkflowRouting workflows;
    private final ApproverDirectory approvers;
    private final EntityManager entities;
    private final ExecutionMapper mapper;
    private final ObjectMapper json;
    private final AuditWriter audit;
    private final ApplicationEventPublisher events;

    ExecutionService(InstanceRepository instances, TaskRepository tasks, WorkflowRouting workflows,
            ApproverDirectory approvers, EntityManager entities, ExecutionMapper mapper, ObjectMapper json,
            AuditWriter audit, ApplicationEventPublisher events) {
        this.instances = instances;
        this.tasks = tasks;
        this.workflows = workflows;
        this.approvers = approvers;
        this.entities = entities;
        this.mapper = mapper;
        this.json = json;
        this.audit = audit;
        this.events = events;
    }

    /**
     * Creates and audits a draft pinned to a published definition.
     *
     * @param input definition version and JSON object payload
     * @param actor acting user's ID and audit metadata
     * @return the new draft
     * @throws ResponseStatusException with HTTP 400 for a non-object payload, 404 for a hidden definition, or 409 for an unpublished definition
     */
    @PreAuthorize("hasRole('EMPLOYEE')")
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ExecutionDtos.InstanceView create(ExecutionDtos.CreateInstance input, Actor actor) {
        if (!input.payload().isObject()) {
            throw badRequest("Payload must be a JSON object");
        }
        UUID tenantId = TenantContext.requireTenantId();
        workflows.requirePublished(input.workflowDefinitionId());
        var instance = new WorkflowInstance(tenantId, input.workflowDefinitionId(), actor.id(), input.payload(), now());
        entities.persist(instance);
        entities.flush();
        var created = mapper.instance(instance);
        record(actor, EntityType.WORKFLOW_INSTANCE, instance.getId(), "CREATED", null, created);
        return created;
    }

    /**
     * Locks the owned request, records submission and review, and routes until a step
     * is assigned or the instance completes.
     *
     * @param id instance ID
     * @param actor acting user's ID and audit metadata
     * @return the state after initial routing
     * @throws ResponseStatusException with HTTP 404 if the owned instance is not visible
     * @throws InvalidStateTransitionException if submission is not allowed
     */
    @PreAuthorize("hasRole('EMPLOYEE')")
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ExecutionDtos.InstanceView submit(UUID id, Actor actor) {
        UUID tenantId = TenantContext.requireTenantId();
        var instance = instances.lockOwnedInstance(tenantId, id, actor.id()).orElseThrow(this::notFound);
        Instant now = now();
        move(instance, InstanceStatus.SUBMITTED, actor, now);
        move(instance, InstanceStatus.IN_REVIEW, actor, now);
        advance(tenantId, instance, plan(instance), actor, now);
        return mapper.instance(instance);
    }

    /**
     * Locks and cancels an owned instance in draft or submitted state.
     *
     * @param id instance ID
     * @param actor acting user's ID and audit metadata
     * @return the cancelled instance
     * @throws ResponseStatusException with HTTP 404 if the owned instance is not visible
     * @throws InvalidStateTransitionException if cancellation is not allowed
     */
    @PreAuthorize("hasRole('EMPLOYEE')")
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ExecutionDtos.InstanceView cancel(UUID id, Actor actor) {
        UUID tenantId = TenantContext.requireTenantId();
        var instance = instances.lockOwnedInstance(tenantId, id, actor.id()).orElseThrow(this::notFound);
        move(instance, InstanceStatus.CANCELLED, actor, now());
        return mapper.instance(instance);
    }

    /**
     * Locks the parent instance before reloading the task, then verifies assignment and the
     * expected optimistic version. Resolution is flushed before inserting any successor to
     * preserve the one-pending-task constraint.
     *
     * @param id approval task ID
     * @param input command, expected version, and optional delegate
     * @param actor acting user's ID and audit metadata
     * @return the acted-on task, not its successor
     * @throws ResponseStatusException with HTTP 404 if hidden or unassigned, or 400 for invalid delegation arguments
     * @throws InvalidStateTransitionException if stale or the task or instance cannot accept the action
     */
    @PreAuthorize("hasRole('APPROVER')")
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ExecutionDtos.TaskView act(UUID id, ExecutionDtos.TaskAction input, Actor actor) {
        UUID tenantId = TenantContext.requireTenantId();
        UUID instanceId = tasks.findAssignedInstanceId(tenantId, id, actor.id()).orElseThrow(this::notFound);
        var instance = lockInstance(tenantId, instanceId);
        var task = loadTask(tenantId, id);
        if (!task.getAssigneeId().equals(actor.id())) {
            throw notFound();
        }
        if (!task.getVersion().equals(input.version())) {
            throw new InvalidStateTransitionException("Task version is stale");
        }
        requireActionable(instance, task);
        Instant now = now();
        if (input.action() == ExecutionDtos.Action.DELEGATE) {
            requireApprover(input.delegateTo());
            var before = mapper.task(task);
            task.delegate(input.delegateTo(), now);
            entities.flush();
            record(actor, EntityType.APPROVAL_TASK, id, "DELEGATED", before, mapper.task(task));
            notify(task, Type.TASK_ASSIGNED);
            return mapper.task(task);
        }
        if (input.delegateTo() != null) {
            throw badRequest("delegateTo is only valid for DELEGATE");
        }
        switch (input.action()) {
            case APPROVE -> {
                resolve(task, TaskStatus.APPROVED, actor, now);
                List<RoutingStep> ordered = plan(instance);
                int current = stepIndex(ordered, task.getWorkflowStepId());
                advance(tenantId, instance, ordered.subList(current + 1, ordered.size()), actor, now);
            }
            case REJECT -> {
                resolve(task, TaskStatus.REJECTED, actor, now);
                move(instance, InstanceStatus.REJECTED, actor, now);
            }
            case RETURN -> {
                resolve(task, TaskStatus.RETURNED, actor, now);
                move(instance, InstanceStatus.RETURNED, actor, now);
            }
            case DELEGATE -> throw new IllegalStateException("Delegation is handled separately");
        }
        return mapper.task(task);
    }

    /**
     * Closes an overdue first attempt and creates a replacement with a fresh SLA deadline.
     * Both changes share the same transaction and are audited.
     *
     * @param id overdue task ID
     * @param actor acting user's ID and audit metadata
     * @return the replacement task
     * @throws ResponseStatusException with HTTP 404 if hidden or 400 if the target approver is ineligible
     * @throws InvalidStateTransitionException if the attempt cannot be escalated
     */
    @PreAuthorize("hasRole('TENANT_ADMIN')")
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ExecutionDtos.TaskView escalate(UUID id, Actor actor) {
        UUID tenantId = TenantContext.requireTenantId();
        var instance = lockInstance(tenantId, tasks.findInstanceId(tenantId, id).orElseThrow(this::notFound));
        var current = loadTask(tenantId, id);
        requireActionable(instance, current);
        Instant now = now();
        if (current.getDueAt() == null || current.getDueAt().isAfter(now) || current.getAttemptNumber() != 1) {
            throw new InvalidStateTransitionException("Only overdue initial tasks can be escalated");
        }
        List<RoutingStep> ordered = plan(instance);
        RoutingStep step = ordered.get(stepIndex(ordered, current.getWorkflowStepId()));
        UUID alternate = step.escalationApproverId();
        if (alternate == null || alternate.equals(current.getAssigneeId())) {
            throw new InvalidStateTransitionException("No distinct escalation approver is configured");
        }
        requireApprover(alternate);
        resolve(current, TaskStatus.ESCALATED, actor, now);
        return mapper.task(addTask(tenantId, instance, step, alternate, 2, TaskStatus.PENDING, actor, now));
    }

    /**
     * Lists tenant instances, filtering by requester unless elevated access was established.
     *
     * @param actor requester ID used for owner-scoped access
     * @param elevated whether the caller verified tenant admin or auditor access
     * @param page zero-based page number
     * @param size positive page capacity
     * @return matching instances
     * @throws IllegalArgumentException if page or size is invalid
     */
    @PreAuthorize("hasAnyRole('EMPLOYEE', 'TENANT_ADMIN', 'AUDITOR')")
    @Transactional(readOnly = true)
    public ExecutionDtos.PageView<ExecutionDtos.InstanceView> list(UUID actor, boolean elevated, int page, int size) {
        UUID tenantId = TenantContext.requireTenantId();
        var paging = PageRequest.of(page, size, Sort.by(Sort.Order.desc("createdAt"), Sort.Order.asc("id")));
        var found = elevated ? instances.findByTenantId(tenantId, paging)
                : instances.findByTenantIdAndRequesterId(tenantId, actor, paging);
        return ExecutionDtos.PageView.of(found.map(mapper::instance));
    }

    /**
     * Reads a tenant instance subject to caller-supplied ownership scope.
     *
     * @param id instance ID
     * @param actor requester ID used for owner-scoped access
     * @param elevated whether the caller verified tenant admin or auditor access
     * @return the visible instance
     * @throws ResponseStatusException with HTTP 404 if the instance is not visible
     */
    @PreAuthorize("hasAnyRole('EMPLOYEE', 'TENANT_ADMIN', 'AUDITOR')")
    @Transactional(readOnly = true)
    public ExecutionDtos.InstanceView get(UUID id, UUID actor, boolean elevated) {
        return mapper.instance(visibleInstance(id, actor, elevated));
    }

    /**
     * Reads tasks for a visible instance ordered by configured step and attempt number.
     *
     * @param id instance ID
     * @param actor requester ID used for owner-scoped access
     * @param elevated whether the caller verified tenant admin or auditor access
     * @return ordered task history
     * @throws ResponseStatusException with HTTP 404 if the instance is not visible
     */
    @PreAuthorize("hasAnyRole('EMPLOYEE', 'TENANT_ADMIN', 'AUDITOR')")
    @Transactional(readOnly = true)
    public List<ExecutionDtos.TaskView> history(UUID id, UUID actor, boolean elevated) {
        var instance = visibleInstance(id, actor, elevated);
        Map<UUID, Integer> order = new HashMap<>();
        List<RoutingStep> ordered = plan(instance);
        for (int index = 0; index < ordered.size(); index++) {
            order.put(ordered.get(index).id(), index);
        }
        return tasks.findByTenantIdAndWorkflowInstanceId(TenantContext.requireTenantId(), id).stream()
                .sorted(Comparator.comparingInt((ApprovalTask task) -> order.get(task.getWorkflowStepId()))
                        .thenComparingInt(ApprovalTask::getAttemptNumber))
                .map(mapper::task).toList();
    }

    /**
     * Lists assigned pending tasks ordered by due time, creation time, and ID.
     *
     * @param actor current assignee ID
     * @param page zero-based page number
     * @param size positive page capacity
     * @return the matching task page
     * @throws IllegalArgumentException if page or size is invalid
     */
    @PreAuthorize("hasRole('APPROVER')")
    @Transactional(readOnly = true)
    public ExecutionDtos.PageView<ExecutionDtos.TaskView> inbox(UUID actor, int page, int size) {
        var paging = PageRequest.of(page, size, Sort.by("dueAt", "createdAt", "id"));
        return ExecutionDtos.PageView.of(tasks.findByTenantIdAndAssigneeIdAndStatus(
                TenantContext.requireTenantId(), actor, TaskStatus.PENDING, paging).map(mapper::task));
    }

    /**
     * Reads an assigned task and its instance in one repeatable-read transaction.
     *
     * @param id task ID
     * @param actor current assignee ID
     * @return task and instance snapshots
     * @throws ResponseStatusException with HTTP 404 if inaccessible or assigned to another user
     */
    @PreAuthorize("hasRole('APPROVER')")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ExecutionDtos.TaskDetail taskDetail(UUID id, UUID actor) {
        UUID tenantId = TenantContext.requireTenantId();
        var task = loadTask(tenantId, id);
        if (!task.getAssigneeId().equals(actor)) {
            throw notFound();
        }
        var instance = instances.findByTenantIdAndId(tenantId, task.getWorkflowInstanceId())
                .orElseThrow(this::notFound);
        return new ExecutionDtos.TaskDetail(mapper.task(task), mapper.instance(instance));
    }

    private WorkflowInstance visibleInstance(UUID id, UUID actor, boolean elevated) {
        return instances.findByTenantIdAndId(TenantContext.requireTenantId(), id)
                .filter(instance -> elevated || instance.getRequesterId().equals(actor))
                .orElseThrow(this::notFound);
    }

    private WorkflowInstance lockInstance(UUID tenantId, UUID instanceId) {
        // All actions lock the aggregate before loading mutable task state.
        return instances.lockInstance(tenantId, instanceId).orElseThrow(this::notFound);
    }

    private ApprovalTask loadTask(UUID tenantId, UUID id) {
        return tasks.findByTenantIdAndId(tenantId, id).orElseThrow(this::notFound);
    }

    private void requireActionable(WorkflowInstance instance, ApprovalTask task) {
        if (instance.getStatus() != InstanceStatus.IN_REVIEW) {
            throw new InvalidStateTransitionException("Task requires an instance in review");
        }
        task.requirePending();
    }

    private void requireApprover(UUID id) {
        if (id == null || !approvers.findEnabledApprovers(Set.of(id)).contains(id)) {
            throw badRequest("Target must be an enabled approver in this tenant");
        }
    }

    private List<RoutingStep> plan(WorkflowInstance instance) {
        return workflows.plan(instance.getWorkflowDefinitionId(), instance.getPayload());
    }

    private int stepIndex(List<RoutingStep> ordered, UUID id) {
        for (int index = 0; index < ordered.size(); index++) {
            if (ordered.get(index).id().equals(id)) {
                return index;
            }
        }
        throw new IllegalStateException("Task step missing from pinned workflow");
    }

    private void advance(UUID tenantId, WorkflowInstance instance, List<RoutingStep> ordered, Actor actor, Instant now) {
        for (RoutingStep step : ordered) {
            TaskStatus status = step.matches() ? TaskStatus.PENDING : TaskStatus.SKIPPED;
            addTask(tenantId, instance, step, step.approverId(), 1, status, actor, now);
            if (status == TaskStatus.PENDING) {
                return;
            }
        }
        move(instance, InstanceStatus.APPROVED, actor, now);
    }

    private ApprovalTask addTask(UUID tenantId, WorkflowInstance instance, RoutingStep step, UUID assignee,
            int attempt, TaskStatus status, Actor actor, Instant now) {
        Instant dueAt = status == TaskStatus.PENDING && step.slaHours() != null
                ? now.plus(step.slaHours(), ChronoUnit.HOURS) : null;
        var task = new ApprovalTask(tenantId, instance, step.id(), assignee, attempt, now, dueAt);
        if (status == TaskStatus.SKIPPED) {
            task.resolve(status, now);
        }
        entities.persist(task);
        entities.flush();
        record(actor, EntityType.APPROVAL_TASK, task.getId(),
                status == TaskStatus.SKIPPED ? "SKIPPED" : "ASSIGNED", null, mapper.task(task));
        if (status == TaskStatus.PENDING) {
            notify(task, Type.TASK_ASSIGNED);
        }
        return task;
    }

    private void resolve(ApprovalTask task, TaskStatus status, Actor actor, Instant now) {
        var before = mapper.task(task);
        task.resolve(status, now);
        // Release the pending-task unique index entry before assigning a successor.
        entities.flush();
        record(actor, EntityType.APPROVAL_TASK, task.getId(), status.name(), before, mapper.task(task));
        notify(task, Type.TASK_COMPLETED);
    }

    private void move(WorkflowInstance instance, InstanceStatus target, Actor actor, Instant now) {
        var before = mapper.instance(instance);
        instance.moveTo(target, now);
        entities.flush();
        record(actor, EntityType.WORKFLOW_INSTANCE, instance.getId(), target.name(), before, mapper.instance(instance));
    }

    private void record(Actor actor, EntityType type, UUID id, String action, Object before, Object after) {
        audit.append(actor, type, id, action, before == null ? null : json.valueToTree(before), json.valueToTree(after));
    }

    private void notify(ApprovalTask task, Type type) {
        events.publishEvent(new TaskNotification(task.getId(), task.getWorkflowInstanceId(), task.getAssigneeId(),
                type, task.getStatus().name()));
    }

    private Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    private ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Instance or task not found");
    }

    private ResponseStatusException badRequest(String detail) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, detail);
    }
}
