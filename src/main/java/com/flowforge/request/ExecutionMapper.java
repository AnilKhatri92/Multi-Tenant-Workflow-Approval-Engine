package com.flowforge.request;

import org.mapstruct.Mapper;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = "spring", unmappedTargetPolicy = ReportingPolicy.ERROR)
interface ExecutionMapper {
    ExecutionDtos.InstanceView instance(WorkflowInstance instance);

    ExecutionDtos.TaskView task(ApprovalTask task);
}
