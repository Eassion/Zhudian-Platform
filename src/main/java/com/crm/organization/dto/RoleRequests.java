package com.crm.organization.dto;

import com.crm.organization.model.RoleModels.ScopeType;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.util.Set;

public final class RoleRequests {
    private RoleRequests() {}

    public abstract static class StrictInput {
        @JsonAnySetter
        public void rejectUnknown(String key, Object value) {
            throw new IllegalArgumentException("不支持的角色字段");
        }
    }

    public static final class CreateInput extends StrictInput {
        @NotBlank public String code;
        @NotBlank public String name;
        @Size(max = 8000) public String description;
        public Boolean enabled;
        @JsonSetter(nulls = Nulls.FAIL)
        public Set<@NotBlank @Size(max = 100) String> permissionCodes;
        @JsonSetter(nulls = Nulls.FAIL)
        public String roleType;
        @JsonSetter(nulls = Nulls.FAIL) @Positive
        public Long copyFromRoleId;
        private String businessCode;
        private boolean businessSupplied;

        @JsonSetter
        public void setBusinessCode(String code) {
            businessSupplied = true;
            businessCode = code;
        }

        public String businessCode() { return businessCode; }

        // 旧 POST 允许显式授予权限点。传入任何新字段（包括 businessCode: null）即按新契约校验。
        public boolean legacy() {
            return roleType == null && !businessSupplied && copyFromRoleId == null && permissionCodes != null;
        }
    }

    public static final class PatchInput extends StrictInput {
        @NotNull @Pattern(regexp = "[1-9][0-9]{0,18}") public String version;
        @JsonSetter(nulls = Nulls.FAIL) public String name;
        @Size(max = 8000) private String description;
        private boolean descriptionSupplied;

        @JsonSetter
        public void setDescription(String value) {
            descriptionSupplied = true;
            description = value;
        }

        public String description() { return description; }
        public boolean hasDescription() { return descriptionSupplied; }
    }

    public record RoleInput(
            @NotBlank String code,
            @NotBlank String name,
            @Size(max = 8000) String description,
            Boolean enabled,
            @NotNull Set<@NotBlank @Size(max = 100) String> permissionCodes,
            @Pattern(regexp = "[1-9][0-9]{0,18}") String version) {
        @JsonAnySetter
        public void rejectUnknown(String key, Object value) {
            throw new IllegalArgumentException("不支持的角色字段");
        }
    }

    public record GrantInput(@NotNull @Positive Long roleId, @NotNull ScopeType scopeType,
                             @Positive Long departmentId) {}
}
