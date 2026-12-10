package com.crm.organization.dto;

import com.crm.organization.model.RoleModels.ScopeType;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.util.Set;

public final class RoleRequests {
    private RoleRequests() {}

    public record RoleInput(
            @NotBlank @Size(max = 64) String code,
            @NotBlank @Size(max = 128) String name,
            @Size(max = 8000) String description,
            Boolean enabled,
            @NotNull Set<@NotBlank @Size(max = 100) String> permissionCodes) {}

    public record GrantInput(@NotNull @Positive Long roleId, @NotNull ScopeType scopeType,
                             @Positive Long departmentId) {}
}
