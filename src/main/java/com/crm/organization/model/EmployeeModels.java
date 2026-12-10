package com.crm.organization.model;

import java.time.LocalDate;
import java.time.LocalDateTime;

public final class EmployeeModels {
    private EmployeeModels() {}

    public enum EmploymentStatus { PENDING, ACTIVE, LEFT }
    public enum AccountStatus { PENDING, ACTIVE, FROZEN, DISABLED }

    public record Employee(long id, String employeeNo, String name, Long managerId, String jobTitle,
                           EmploymentStatus employmentStatus, LocalDate entryDate, String phone, String email) {}

    public record Membership(long departmentId, String departmentName, boolean primary) {}

    public record Account(long id, String loginName, AccountStatus status) {}

    public record FeishuAccount(long employeeId, String tenantKey, String userId, LocalDateTime boundAt) {}
}
