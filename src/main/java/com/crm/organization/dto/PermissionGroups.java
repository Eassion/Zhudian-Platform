package com.crm.organization.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import java.util.List;
import java.util.Set;

public final class PermissionGroups {
    private PermissionGroups() {}

    public record Members(@NotNull Set<@NotNull @Positive Long> employeeIds,
                          @NotNull Set<@NotNull @Positive Long> departmentIds,
                          @NotNull Set<@NotNull @Positive Long> roleIds) {}

    public enum Scope { SELF, DEPARTMENT, DEPARTMENT_TREE, COMPANY, CUSTOM, CUSTOM_TREE }

    public record Action(@NotBlank String objectCode, @NotBlank String actionCode,
                         @NotNull Scope scopeType, @NotNull Set<@NotNull @Positive Long> departmentIds) {}

    public record Input(@NotBlank @Size(max=128) String name, @NotNull Boolean enabled,
                        @NotNull @Valid Members members, @NotNull List<@NotNull @Valid Action> actions) {
        public Input {
            if (name != null) name = name.strip();
        }
    }

    public record Summary(long id, String name, boolean enabled, int memberCount, int objectCount) {}
    public record Target(String code, String name, List<String> actions) {}
    public record Ref(String type, long id, String name, boolean active) {}
    public record Detail(long id, String name, boolean enabled, Members members, List<Action> actions,
                         List<Ref> references) {}
}
