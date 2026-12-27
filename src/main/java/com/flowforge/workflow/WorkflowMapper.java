package com.flowforge.workflow;

import java.util.List;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.ReportingPolicy;

/**
 * Maps definition and step entities for API reads and for copying a version into a new draft.
 */
@Mapper(componentModel = "spring", unmappedTargetPolicy = ReportingPolicy.ERROR)
interface WorkflowMapper {
    @Mapping(target = "steps", source = "steps")
    WorkflowDtos.WorkflowView toView(WorkflowDefinition definition, List<WorkflowStep> steps);

    WorkflowDtos.StepView toView(WorkflowStep step);

    WorkflowDtos.StepInput toInput(WorkflowStep step);
}
