package com.crm.organization.dto;

import com.crm.organization.model.EmployeeModels.AccountStatus;
import com.crm.organization.model.EmployeeModels.EmploymentStatus;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;
import java.util.Locale;
import java.util.Set;

public final class EmployeeRequests {
    private EmployeeRequests() {}

    private static String normalizeEmail(String email) {
        return email == null || email.isBlank() ? null : email.strip().toLowerCase(Locale.ROOT);
    }

    public record EmployeeInput(
            @NotBlank @Size(max = 64) String employeeNo,
            @NotBlank @Size(max = 128) String name,
            @Positive Long managerId,
            @Size(max = 128) String jobTitle,
            EmploymentStatus employmentStatus,
            LocalDate entryDate,
            @Size(max = 32) String phone,
            @Email @Size(max = 254) String email) {
        public EmployeeInput {
            email = normalizeEmail(email);
        }
    }

    public record EmployeeCreate(
            @NotBlank @Size(max = 64) String employeeNo,
            @NotBlank @Size(max = 128) String name,
            @Positive Long managerId,
            @Size(max = 128) String jobTitle,
            EmploymentStatus employmentStatus,
            LocalDate entryDate,
            @Size(max = 32) String phone,
            @Email @Size(max = 254) String email,
            @Positive Long primaryDepartmentId,
            Set<@NotNull @Positive Long> additionalDepartmentIds) {
        public EmployeeCreate {
            email = normalizeEmail(email);
        }

        public EmployeeInput profile() {
            return new EmployeeInput(employeeNo, name, managerId, jobTitle, employmentStatus, entryDate, phone, email);
        }

        public EmployeeDepartments departments() {
            return new EmployeeDepartments(primaryDepartmentId, additionalDepartmentIds);
        }
    }

    public record EmployeeDepartments(
            @Positive Long primaryDepartmentId, Set<@NotNull @Positive Long> additionalDepartmentIds) {}

    public record AccountInput(
            @NotBlank @Size(max = 128) String loginName,
            @Size(min = 12, max = 72) String password,
            @NotNull AccountStatus status) {}

    public record FeishuAccountInput(
            @NotBlank @Size(max = 128) String tenantKey,
            @NotBlank @Size(max = 128) String userId) {}
}
