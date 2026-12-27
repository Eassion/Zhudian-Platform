package com.crm.organization.service;

import com.crm.auth.AuthSessions;
import com.crm.common.exception.ApiErrors;
import com.crm.organization.model.DepartmentScope;
import com.crm.organization.repository.DepartmentPeople;
import com.crm.organization.model.RoleModels.ScopeType;
import com.crm.organization.repository.EmployeeRepository;
import com.crm.organization.repository.RoleRepository;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import static com.crm.organization.dto.EmployeeRequests.*;
import static com.crm.organization.model.EmployeeModels.*;
import static com.crm.organization.service.OrganizationAccess.EMPLOYEE_MANAGE;
import static com.crm.organization.service.OrganizationAccess.EMPLOYEE_READ;

@Service
public class EmployeeService {
    private final EmployeeRepository employees;
    private final RoleRepository roles;
    private final OrganizationAccess access;
    private final OrganizationWrites writes;
    private final DepartmentService departments;
    private final JdbcClient jdbc;
    private final AuthSessions sessions;
    private final DepartmentPeople people;

    EmployeeService(EmployeeRepository employees, RoleRepository roles,
                    OrganizationAccess access, OrganizationWrites writes, DepartmentService departments,
                    JdbcClient jdbc, AuthSessions sessions, DepartmentPeople people) {
        this.employees = employees;
        this.roles = roles;
        this.access = access;
        this.writes = writes;
        this.departments = departments;
        this.jdbc = jdbc;
        this.sessions = sessions;
        this.people = people;
    }

    @Transactional(readOnly = true)
    public FeishuAccount getFeishuAccount(String login, long id) {
        var scope = access.scope(access.employeeId(login), EMPLOYEE_READ);
        requireVisibleEmployee(id, scope);
        return employees.findFeishuAccount(id)
                .orElseThrow(() -> ApiErrors.notFound("员工尚未绑定飞书账号"));
    }

    public FeishuAccount bindFeishuAccount(String login, long id, FeishuAccountInput input) {
        return writes.runIdentityChange(() -> {
            lockEmployeeForFeishuChange(login, id);
            try {
                return employees.saveFeishuAccount(id, input.tenantKey().strip(), input.userId().strip());
            } catch (DuplicateKeyException ex) {
                throw ApiErrors.conflict("该飞书账号已绑定其他员工");
            }
        });
    }

    public void unbindFeishuAccount(String login, long id) {
        writes.runIdentityChange(() -> {
            lockEmployeeForFeishuChange(login, id);
            employees.deleteFeishuAccount(id);
            return null;
        });
    }

    boolean checkAdministratorEdit(long actor, long id) {
        boolean administrator = roles.hasAdministratorGrant(id);
        if (administrator) {
            access.requireAdministrator(actor);
        }
        return administrator;
    }

    private void lockEmployeeForFeishuChange(String login, long id) {
        long actor = access.employeeId(login);
        access.requireCompany(actor, EMPLOYEE_MANAGE);
        checkAdministratorEdit(actor, id);
        // 先锁住员工记录，使首次绑定和解绑在多个后端实例之间也能串行执行。
        if (!employees.lockById(id)) {
            throw ApiErrors.notFound("员工不存在");
        }
    }

    private Employee requireVisibleEmployee(long id, DepartmentScope scope) {
        return employees.findVisibleById(id, scope)
                .orElseThrow(() -> ApiErrors.notFound("员工不存在或不在可见范围内"));
    }

    Employee requireEmployee(long id) {
        return employees.findById(id).orElseThrow(() -> ApiErrors.notFound("员工不存在"));
    }

    Runnable planDepartments(long actor, long id, EmploymentStatus status, EmployeeDepartments input, boolean administrator) {
        Long primary = input.primaryDepartmentId();
        var desired = new LinkedHashSet<Long>();
        if (input.additionalDepartmentIds() != null) {
            desired.addAll(input.additionalDepartmentIds());
        }
        if (primary != null && !desired.add(primary)) {
            throw ApiErrors.badRequest("主部门不能重复出现在兼职部门中");
        }
        if (status == EmploymentStatus.ACTIVE && primary == null && !(administrator && desired.isEmpty())) {
            throw ApiErrors.conflict("在职员工必须有一个主部门");
        }
        List<Membership> current = employees.findMemberships(id);
        Set<Long> currentIds = new HashSet<>();
        for (Membership membership : current) {
            currentIds.add(membership.departmentId());
        }
        for (long departmentId : desired) {
            if (status == EmploymentStatus.ACTIVE || !currentIds.contains(departmentId)) {
                departments.requireEnabled(departmentId);
            }
        }
        Long oldPrimary = current.stream().filter(Membership::primary).map(Membership::departmentId).findFirst().orElse(null);
        if (desired.equals(currentIds) && Objects.equals(oldPrimary, primary)) return null;
        var additions = new HashSet<>(desired);
        additions.removeAll(currentIds);
        access.guardDepartments(actor, additions);
        if (primary != null && !primary.equals(oldPrimary)) access.guardEmployeeGroups(actor, Set.of(id), true);
        return () -> {
            for (Membership membership : current) {
                long departmentId = membership.departmentId();
                if (!desired.contains(departmentId)) {
                    employees.removeMembership(id, departmentId);
                } else if (membership.primary() && !Objects.equals(primary, departmentId)) {
                    employees.setPrimary(id, departmentId, false);
                }
            }
            for (long departmentId : desired) {
                if (!currentIds.contains(departmentId)) {
                    employees.addMembership(id, departmentId, false);
                }
            }
            if (primary != null) {
                employees.setPrimary(id, primary, true);
            }
            people.clearInvalidManagers(id, actor);
        };
    }

    void requireOrdinaryMembership(long id) {
        if (requireEmployee(id).employmentStatus() == EmploymentStatus.ACTIVE) {
            validateActiveMembership(employees.findMemberships(id), false);
        }
    }

    private void validateActiveMembership(List<Membership> memberships, boolean administrator) {
        if (administrator && memberships.isEmpty()) {
            return;
        }
        if (memberships.stream().noneMatch(Membership::primary)) {
            throw ApiErrors.conflict("在职员工必须有一个主部门");
        }
        for (Membership membership : memberships) {
            departments.requireEnabled(membership.departmentId());
        }
    }

    void validateManager(long id, Long managerId) {
        if (managerId != null && requireEmployee(managerId).employmentStatus() != EmploymentStatus.ACTIVE) {
            throw ApiErrors.conflict("直属上级必须在职");
        }
        HierarchyChecks.checkHierarchy(id, managerId, manager -> requireEmployee(manager).managerId());
    }

    void changeManager(long actor, long id, Long managerId) {
        jdbc.sql("UPDATE org_employee SET manager_id=?,updated_by=? WHERE id=?").params(managerId, actor, id).update();
    }

    void resign(long actor, long id, String reason) {
        access.protectLastAdministrator(id);
        jdbc.sql("""
                UPDATE org_employee SET employment_status='LEFT',resignation_date=UTC_TIMESTAMP(6),
                       resignation_reason=?,updated_by=? WHERE id=?
                """).params(reason, actor, id).update();
        deactivate(actor, id);
    }

    private void deactivate(long actor, long id) {
        people.clearInvalidManagers(id, actor);
        sessions.revokeEmployee(id);
    }

    private String nextNumber() {
        long number = jdbc.sql("SELECT next_value FROM org_employee_sequence WHERE prefix='ZD' FOR UPDATE")
                .query(Long.class).single();
        for (int attempt = 0; attempt < 1000; attempt++) {
            String candidate = "ZD" + String.format(java.util.Locale.ROOT, "%06d", number++);
            if (!jdbc.sql("SELECT EXISTS(SELECT 1 FROM org_employee WHERE employee_no=?)")
                    .param(candidate).query(Boolean.class).single()) {
                jdbc.sql("UPDATE org_employee_sequence SET next_value=? WHERE prefix='ZD'").param(number).update();
                return candidate;
            }
        }
        throw ApiErrors.conflict("工号连续被占用，请调整工号计数");
    }

    long saveProfile(long actor, Long id, EmployeeInput input) {
        Employee old = id == null ? null : requireEmployee(id);
        boolean admin = id != null && checkAdministratorEdit(actor, id);
        String number = input.employeeNo == null ? "" : input.employeeNo.strip();
        if (number.isEmpty()) {
            if (old != null) throw ApiErrors.badRequest("编辑时工号不能为空");
            number = nextNumber();
        }
        if (old != null && input.hasPrimary() != (input.additionalDepartmentIds != null)) {
            throw ApiErrors.badRequest("主部门及兼职部门须一起提交");
        }
        var status = input.employmentStatus != null ? input.employmentStatus
                : old == null ? EmploymentStatus.PENDING : old.employmentStatus();
        boolean hidden = input.phoneHidden != null ? input.phoneHidden : old != null && old.phoneHidden();
        var type = input.employeeType != null ? input.employeeType : old == null ? EmployeeType.INTERNAL : old.employeeType();
        String phone = input.phone == null || input.phone.isBlank() ? null : input.phone.strip();
        if (phone != null && (phone.contains("*") || phone.contains("＊"))) throw ApiErrors.badRequest("不能保存掩码手机号");
        validateManager(id == null ? 0 : id, input.managerId);
        var profile = new Employee(id == null ? 0 : id, number, input.name.strip(), input.managerId, input.jobTitle,
                status, input.entryDate, phone, input.email(), hidden, type);
        if (old == null) {
            id = employees.insert(profile, actor);
        } else {
            if (status != EmploymentStatus.ACTIVE && admin) access.protectLastAdministrator(id);
            if (status == EmploymentStatus.ACTIVE && old.employmentStatus() != status) {
                access.requireDelegable(actor, roles.findAssignedPermissions(id));
                access.guardEmployeeGroups(actor, Set.of(id), false);
                jdbc.sql("UPDATE org_employee SET resignation_date=NULL,resignation_reason=NULL WHERE id=?").param(id).update();
            }
            employees.update(profile, actor);
        }
        // 组合保存按最终授权验证主部门。后续授权校验失败会整体回滚。
        boolean finalAdmin = admin;
        if (input.roleGrants != null) {
            finalAdmin = input.roleGrants.stream().anyMatch(g -> g.scopeType() == ScopeType.COMPANY
                    && g.departmentId() == null && roles.findRole(g.roleId()).map(r -> r.administrator() && r.enabled()).orElse(false));
            if (finalAdmin) access.requireAdministrator(actor);
        }
        if (old == null || input.hasPrimary()) {
            var change = planDepartments(actor, id, status, input.departments(), finalAdmin);
            if (change != null) change.run();
        } else if (status == EmploymentStatus.ACTIVE) {
            validateActiveMembership(employees.findMemberships(id), finalAdmin);
        }
        if (status == EmploymentStatus.LEFT && (old == null || old.employmentStatus() != status)) {
            resign(actor, id, null);
        } else if (old != null && old.employmentStatus() == EmploymentStatus.ACTIVE && status != EmploymentStatus.ACTIVE) {
            deactivate(actor, id);
        }
        return id;
    }
}
