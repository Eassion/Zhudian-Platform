package com.crm.organization.model;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.LocalDateTime;

public final class RoleModels {
    private RoleModels() {}

    public static final String ADMIN_CODE = "ORG_ADMIN";

    public enum ScopeType { COMPANY, DEPARTMENT, DEPARTMENT_TREE }

    public enum RoleType {
        STANDARD(1), BUSINESS(2);

        private final int value;

        RoleType(int value) { this.value = value; }

        public int value() { return value; }

        public static RoleType fromDatabase(Integer value) {
            if (value != null) {
                for (var type : values()) if (type.value == value) return type;
            }
            return null;
        }
    }

    public record BusinessOption(String code, String name) {}
    public record SuggestedCode(String code) {}

    public record Role(long id, String code, String name, String description, boolean builtin, boolean enabled,
                       RoleType roleType, String businessCode, String businessName,
                       @JsonProperty("isSys") boolean isSys, Long createdBy, Long updatedBy,
                       LocalDateTime createdAt, LocalDateTime updatedAt, String version) {
        public boolean administrator() {
            return builtin && ADMIN_CODE.equals(code);
        }
    }

    public record Permission(String code, String name, boolean supportsDepartmentScope) {}

    public record Grant(long id, long employeeId, long roleId, String roleName, ScopeType scopeType,
                        Long departmentId, LocalDateTime grantedAt, Long grantedBy) {}
}
