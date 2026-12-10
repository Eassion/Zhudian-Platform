package com.crm.organization.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

public record DepartmentInput(
        @NotBlank @Size(max = 64) String code,
        @NotBlank @Size(max = 128) String name,
        @Positive Long parentId,
        @Size(max = 8000) String description,
        Boolean enabled,
        Integer sortOrder) {}
