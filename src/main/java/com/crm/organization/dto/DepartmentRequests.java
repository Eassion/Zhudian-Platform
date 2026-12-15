package com.crm.organization.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.util.List;

public final class DepartmentRequests {
    private DepartmentRequests() {}

    public record Order(@NotEmpty List<@NotNull @Valid Siblings> groups) {}
    public record Siblings(@Positive Long parentId, @NotEmpty List<@NotNull @Positive Long> ids,
                           List<@NotNull @Positive Long> originalIds) {}
    public record Managers(@NotNull List<@NotNull @Positive Long> employeeIds) {}

    public enum Operation { MERGE, DISABLE, COPY, DELETE }
    public record Preview(@NotNull Operation operation, @Positive Long targetId) {}
    public record Confirm(@Positive Long targetId, @NotNull @Size(min = 1, max = 128) String confirmation) {}
}
