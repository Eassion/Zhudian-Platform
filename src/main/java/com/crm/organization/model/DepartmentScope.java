package com.crm.organization.model;

import java.util.Set;

public record DepartmentScope(boolean company, Set<Long> departmentIds) {
    public boolean includes(long departmentId) {
        return company || departmentIds.contains(departmentId);
    }
}
