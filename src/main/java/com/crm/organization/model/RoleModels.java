package com.crm.organization.model;

import java.time.LocalDateTime;

public final class RoleModels {
    private RoleModels() {}

    public static final String ADMIN_CODE = "ORG_ADMIN";

    public enum ScopeType { COMPANY, DEPARTMENT, DEPARTMENT_TREE }

    public record Role(long id, String code, String name, String description, boolean builtin, boolean enabled) {
        public boolean administrator() {
            return builtin && ADMIN_CODE.equals(code);
        }
    }

    public record Permission(String code, String name, boolean supportsDepartmentScope) {}

    public record Grant(long id, long employeeId, long roleId, String roleName, ScopeType scopeType,
                        Long departmentId, LocalDateTime grantedAt, Long grantedBy) {}
}
