package com.crm.organization.service;

import com.crm.auth.AuthSessions;
import com.crm.common.exception.ApiErrors;
import com.crm.common.security.PasswordPolicy;
import com.crm.common.web.Page;
import com.crm.organization.model.DepartmentScope;
import com.crm.organization.repository.AccountRepository;
import com.crm.organization.repository.DepartmentPeople;
import com.crm.organization.repository.EmployeeRepository;
import com.crm.organization.repository.RoleRepository;
import com.crm.organization.vo.EmployeeDetail;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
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
    private final AccountRepository accounts;
    private final RoleRepository roles;
    private final OrganizationAccess access;
    private final OrganizationWrites writes;
    private final DepartmentService departments;
    private final PasswordEncoder encoder;
    private final AuthSessions sessions;
    private final DepartmentPeople people;

    EmployeeService(EmployeeRepository employees, AccountRepository accounts, RoleRepository roles,
                    OrganizationAccess access, OrganizationWrites writes, DepartmentService departments,
                    PasswordEncoder encoder, AuthSessions sessions, DepartmentPeople people) {
        this.employees = employees;
        this.accounts = accounts;
        this.roles = roles;
        this.access = access;
        this.writes = writes;
        this.departments = departments;
        this.encoder = encoder;
        this.sessions = sessions;
        this.people = people;
    }

    // 在登录人的员工可见范围内应用筛选条件并分页查询。
    @Transactional(readOnly = true)
    public Page<Employee> search(String login, String keyword, Long departmentId, EmploymentStatus status,
                                 int page, int size) {
        var scope = access.scope(access.employeeId(login), EMPLOYEE_READ);
        return employees.search(keyword, departmentId, status, scope, page, size);
    }

    // 查询可见的员工详情，并按权限过滤返回的任职部门。
    @Transactional(readOnly = true)
    public EmployeeDetail get(String login, long id) {
        var scope = access.scope(access.employeeId(login), EMPLOYEE_READ);
        Employee employee = requireVisibleEmployee(id, scope);
        List<Membership> memberships = employees.findMemberships(id);
        if (!scope.company()) {
            memberships = memberships.stream().filter(item -> scope.includes(item.departmentId())).toList();
        }
        return new EmployeeDetail(employee, memberships);
    }

    // 校验直属上级和任职要求，将员工档案与部门关系写入同一个事务。
    public EmployeeDetail create(String login, EmployeeCreate input) {
        return writes.runIdentityChange(() -> {
            long actor = access.employeeId(login);
            access.requireCompany(actor, EMPLOYEE_MANAGE);
            EmployeeInput profile = input.profile();
            EmploymentStatus status = defaultStatus(profile, EmploymentStatus.PENDING);
            if (profile.managerId() != null) {
                requireEmployee(profile.managerId());
            }
            long id = employees.insert(toEmployee(0, profile, status), actor);
            replaceDepartments(id, status, input.departments(), false);
            return detail(id);
        });
    }

    // 校验汇报链和在职要求后更新员工档案。
    public EmployeeDetail update(String login, long id, EmployeeInput input) {
        return writes.runIdentityChange(() -> {
            long actor = access.employeeId(login);
            access.requireCompany(actor, EMPLOYEE_MANAGE);
            Employee employee = requireEmployee(id);
            boolean administrator = checkAdministratorEdit(actor, id);
            EmploymentStatus status = defaultStatus(input, employee.employmentStatus());
            HierarchyChecks.checkHierarchy(id, input.managerId(), manager -> requireEmployee(manager).managerId());
            if (status == EmploymentStatus.ACTIVE) {
                validateActiveMembership(employees.findMemberships(id), administrator);
                if (employee.employmentStatus() != EmploymentStatus.ACTIVE) {
                    access.requireDelegable(actor, roles.findAssignedPermissions(id));
                }
            } else if (administrator) {
                access.protectLastAdministrator(id);
            }
            employees.update(toEmployee(id, input, status), actor);
            if (employee.employmentStatus() == EmploymentStatus.ACTIVE && status != EmploymentStatus.ACTIVE) {
                people.clearInvalidManagers(id, actor);
                sessions.revokeEmployee(id);
            }
            return detail(id);
        });
    }

    // 在事务内调整员工的主部门和兼职部门，并校验在职员工的主部门要求。
    public EmployeeDetail replaceDepartments(String login, long id, EmployeeDepartments input) {
        return writes.runIdentityChange(() -> {
            long actor = access.employeeId(login);
            access.requireCompany(actor, EMPLOYEE_MANAGE);
            boolean administrator = checkAdministratorEdit(actor, id);
            replaceDepartments(id, requireEmployee(id).employmentStatus(), input, administrator);
            people.clearInvalidManagers(id, actor);
            return detail(id);
        });
    }

    // 校验组织管理员身份后读取员工账号信息。
    @Transactional(readOnly = true)
    public Account getAccount(String login, long id) {
        access.requireAdministrator(access.employeeId(login));
        requireEmployee(id);
        return account(id);
    }

    // 校验账号管理权限，按需保存新密码的哈希并开通或更新员工账号。
    public Account configureAccount(String login, long id, AccountInput input) {
        if (input.password() != null && !PasswordPolicy.isValid(input.password())) {
            throw ApiErrors.badRequest("密码至少需要 12 个字符，且 UTF-8 编码不能超过 72 字节");
        }
        String hash = input.password() == null ? null : encoder.encode(input.password());
        return writes.runIdentityChange(() -> {
            long actor = access.employeeId(login);
            access.requireAdministrator(actor);
            requireEmployee(id);
            Account existing = accounts.findForEmployee(id).orElse(null);
            String username = input.loginName().trim();
            if (existing == null) {
                if (hash == null) {
                    throw ApiErrors.badRequest("开通账号时需要设置密码");
                }
                long accountId = accounts.insert(username, hash, input.status());
                accounts.linkToEmployee(accountId, id, actor);
            } else {
                if (input.status() != AccountStatus.ACTIVE) {
                    access.protectLastAdministrator(id);
                }
                accounts.update(existing.id(), username, hash, input.status());
                if (input.status() == AccountStatus.ACTIVE && hash == null && !accounts.hasPassword(existing.id())) {
                    throw ApiErrors.badRequest("激活账号前需要设置密码");
                }
                if (hash != null || existing.status() != input.status() || !existing.loginName().equals(username)) {
                    sessions.revokeAccount(existing.id());
                }
            }
            return account(id);
        });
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

    private boolean checkAdministratorEdit(long actor, long id) {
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

    private EmployeeDetail detail(long id) {
        return new EmployeeDetail(requireEmployee(id), employees.findMemberships(id));
    }

    private void replaceDepartments(long id, EmploymentStatus status, EmployeeDepartments input, boolean administrator) {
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

    private Account account(long id) {
        return accounts.findForEmployee(id).orElseThrow(() -> ApiErrors.notFound("员工尚未开通账号"));
    }

    private EmploymentStatus defaultStatus(EmployeeInput input, EmploymentStatus defaultValue) {
        return input.employmentStatus() == null ? defaultValue : input.employmentStatus();
    }

    private Employee toEmployee(long id, EmployeeInput input, EmploymentStatus status) {
        return new Employee(id, input.employeeNo().trim(), input.name().trim(), input.managerId(), input.jobTitle(),
                status, input.entryDate(), input.phone(), input.email());
    }
}
