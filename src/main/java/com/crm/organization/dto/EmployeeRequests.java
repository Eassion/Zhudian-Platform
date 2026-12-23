package com.crm.organization.dto;

import com.crm.common.security.PasswordPolicy;
import com.crm.organization.dto.RoleRequests.GrantInput;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import java.time.LocalDate;
import java.util.Locale;
import java.util.Set;

import static com.crm.organization.model.EmployeeModels.*;

public final class EmployeeRequests {
    private EmployeeRequests() {}

    public enum SortBy { id, employeeNo, name, jobTitle, entryDate, primaryDepartment, phone, roles, activated }
    public enum Direction { ASC, DESC }
    public enum RoleMode { ADD, REMOVE, REPLACE }
    public enum DepartmentMode { CHANGE_PRIMARY, ADD_ADDITIONAL, REMOVE_ADDITIONAL, REPLACE }

    public record Search(@Size(max = 128) String keyword, @Positive Long departmentId, Boolean includeChildren,
                         @Positive Long roleId, Set<@NotNull @Positive Long> roleIds,
                         EmployeeType employeeType, EmploymentStatus status,
                         AccountStatus accountStatus, Boolean activated, @Size(max = 128) String name,
                         @Size(max = 128) String jobTitle, @Size(max = 32) String phone,
                         SortBy sortBy, Direction sortOrder, @Min(0) Integer page, @Min(1) @Max(100) Integer size) {
        public Search {
            if (page == null) page = 0;
            if (size == null) size = 20;
            if (sortBy == null) sortBy = SortBy.id;
            if (sortOrder == null) sortOrder = Direction.ASC;
        }
    }

    // 显式 null 表示清空主部门，缺省表示不调整任职。
    public static class DepartmentFields {
        @Positive private Long primaryDepartmentId;
        private boolean primarySupplied;
        @JsonSetter(nulls = Nulls.FAIL)
        public Set<@NotNull @Positive Long> additionalDepartmentIds;

        @JsonSetter
        public void setPrimaryDepartmentId(Long id) {
            primaryDepartmentId = id;
            primarySupplied = true;
        }
        public boolean hasPrimary() { return primarySupplied; }
        public Long primaryDepartmentId() { return primaryDepartmentId; }
        public EmployeeDepartments departments() {
            return new EmployeeDepartments(primaryDepartmentId, additionalDepartmentIds);
        }
    }

    public static final class EmployeeInput extends DepartmentFields {
        @Size(max = 64) public String employeeNo;
        @NotBlank @Size(max = 128) public String name;
        @Positive public Long managerId;
        @Size(max = 128) public String jobTitle;
        public EmploymentStatus employmentStatus;
        public LocalDate entryDate;
        @Size(max = 32) public String phone;
        @Email @Size(max = 254) private String email;
        @JsonSetter(nulls = Nulls.FAIL) public Boolean phoneHidden;
        @JsonSetter(nulls = Nulls.FAIL) public EmployeeType employeeType;
        @Valid @JsonSetter(nulls = Nulls.FAIL) public Provision account;
        @AssertFalse(message = "开户使用系统配置的初始密码") public Boolean generateInitialPassword;
        @JsonSetter(nulls = Nulls.FAIL) public Set<@Valid @NotNull GrantInput> roleGrants;

        @JsonSetter
        public void setEmail(String value) {
            email = value == null || value.isBlank() ? null : value.strip().toLowerCase(Locale.ROOT);
        }
        public String email() { return email; }
    }

    public record EmployeeDepartments(
            @Positive Long primaryDepartmentId, Set<@NotNull @Positive Long> additionalDepartmentIds) {}

    public record Provision(@Size(max = 128) String loginName, @Size(max = PasswordPolicy.MAX_BYTES) String password,
                            AccountStatus status, LoginMethod loginMethod) {
        // 避免旧客户端发送已废弃的开户选项时被静默转为默认密码开户。
        @JsonAnySetter
        public void rejectUnknownOption(String key, Object value) {
            throw new IllegalArgumentException("不支持的开户参数");
        }
    }

    public record AccountInput(@NotBlank @Size(max = 128) String loginName,
                               @Size(min = PasswordPolicy.MIN_LENGTH, max = PasswordPolicy.MAX_BYTES) String password,
                               @NotNull AccountStatus status, LoginMethod loginMethod) {}

    public record FeishuAccountInput(@NotBlank @Size(max = 128) String tenantKey,
                                     @NotBlank @Size(max = 128) String userId) {}

    public record BatchRoles(@NotEmpty @Size(max = 100) Set<@Positive @NotNull Long> employeeIds,
                             RoleMode mode, @NotNull Set<@Valid @NotNull GrantInput> roleGrants) {}
    public record BatchManager(@NotEmpty @Size(max = 100) Set<@Positive @NotNull Long> employeeIds,
                               @JsonProperty(required = true) @Positive Long managerId) {}
    public record BatchStatus(@NotEmpty @Size(max = 100) Set<@Positive @NotNull Long> employeeIds,
                              @NotNull AccountStatus status, @Size(max = 500) String reason) {}
    public record Resign(@NotEmpty @Size(max = 100) Set<@Positive @NotNull Long> employeeIds,
                         @Size(max = 500) String reason) {}
    public static final class BatchDepartments extends DepartmentFields {
        @NotEmpty @Size(max = 100) public Set<@Positive @NotNull Long> employeeIds;
        @NotNull public DepartmentMode mode;
    }
}
