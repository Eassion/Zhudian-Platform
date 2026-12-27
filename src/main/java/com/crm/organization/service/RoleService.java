package com.crm.organization.service;

import com.crm.common.exception.ApiErrors;
import com.crm.organization.dto.RoleRequests.GrantInput;
import com.crm.organization.dto.RoleRequests.RoleInput;
import com.crm.organization.model.EmployeeModels.Employee;
import com.crm.organization.model.EmployeeModels.EmploymentStatus;
import com.crm.organization.repository.RoleRepository;
import com.crm.organization.vo.RoleDetail;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.crm.organization.dto.EmployeeRequests.RoleMode;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static com.crm.organization.model.RoleModels.*;
import static com.crm.organization.service.OrganizationAccess.*;

@Service
public class RoleService {
    private final RoleRepository roles;
    private final OrganizationAccess access;
    private final OrganizationWrites writes;
    private final EmployeeService employees;
    private final DepartmentService departments;

    RoleService(RoleRepository roles, OrganizationAccess access, OrganizationWrites writes,
                EmployeeService employees, DepartmentService departments) {
        this.roles = roles;
        this.access = access;
        this.writes = writes;
        this.employees = employees;
        this.departments = departments;
    }

    // 校验角色查看权限后读取角色列表。
    @Transactional(readOnly = true)
    public List<Role> list(String login) {
        access.requireCompany(access.employeeId(login), ROLE_READ);
        return roles.findRoles();
    }

    // 校验角色查看权限后读取角色和关联权限点。
    @Transactional(readOnly = true)
    public RoleDetail get(String login, long id) {
        access.requireCompany(access.employeeId(login), ROLE_READ);
        return detail(id);
    }

    // 校验角色查看权限后读取系统登记的权限点。
    @Transactional(readOnly = true)
    public List<Permission> permissions(String login) {
        long actor = access.employeeId(login);
        access.requireCompany(actor, ROLE_READ);
        return roles.findPermissions();
    }

    // 校验角色编码和权限分配资格后，在事务内保存角色及其权限点。
    public RoleDetail create(String login, RoleInput input) {
        return writes.run(() -> {
            long actor = access.employeeId(login);
            access.requireCompany(actor, ROLE_MANAGE);
            String code = input.code().trim();
            if (code.equals(ADMIN_CODE)) {
                throw ApiErrors.conflict("该角色编码由系统保留");
            }
            validatePermissions(actor, input.permissionCodes());
            long id = roles.insertRole(code, input.name().trim(), input.description(),
                    false, input.enabled() == null || input.enabled(), actor);
            savePermissions(id, input.permissionCodes());
            return detail(id);
        });
    }

    // 校验角色是否允许编辑及权限是否可分配，再更新角色和权限关系。
    public RoleDetail update(String login, long id, RoleInput input) {
        // 与部门迁移串行，避免校验可分配权限后角色内容发生变化。
        return writes.runIdentityChange(() -> {
            long actor = access.employeeId(login);
            access.requireCompany(actor, ROLE_MANAGE);
            Role role = requireRole(id);
            if (role.builtin()) {
                throw ApiErrors.conflict("内置角色由系统维护");
            }
            if (!role.code().equals(input.code().trim())) {
                throw ApiErrors.conflict("角色编码创建后不能修改");
            }
            access.requireDelegable(actor, roles.findRolePermissions(id));
            validatePermissions(actor, input.permissionCodes());
            boolean enabled = input.enabled() == null ? role.enabled() : input.enabled();
            if (enabled && !role.enabled()) access.guardRoles(actor, Set.of(id));
            roles.updateRole(id, input.name().trim(), input.description(), enabled, actor);
            savePermissions(id, input.permissionCodes());
            return detail(id);
        });
    }

    // 校验角色查看权限和员工是否存在，再读取该员工的角色分配。
    @Transactional(readOnly = true)
    public List<Grant> grants(String login, long employeeId) {
        access.requireCompany(access.employeeId(login), ROLE_READ);
        employees.requireEmployee(employeeId);
        return roles.findGrants(employeeId);
    }

    // 校验员工状态、角色、权限分配资格和生效范围后保存授权。
    public Grant grant(String login, long employeeId, GrantInput input) {
        return writes.runIdentityChange(() -> {
            long actor = access.employeeId(login);
            access.requireCompany(actor, ROLE_ASSIGN);
            employees.checkAdministratorEdit(actor, employeeId);
            validateAddition(actor, employeeId, input);
            long id = roles.insertGrant(employeeId, input.roleId(), input.scopeType(), input.departmentId(), actor);
            return requireGrant(employeeId, id);
        });
    }

    // 校验角色分配的归属和操作人的权限，再撤销这条分配。
    public void revoke(String login, long employeeId, long grantId) {
        writes.runIdentityChange(() -> {
            long actor = access.employeeId(login);
            access.requireCompany(actor, ROLE_ASSIGN);
            employees.checkAdministratorEdit(actor, employeeId);
            Grant grant = requireGrant(employeeId, grantId);
            validateRemoval(actor, employeeId, grant);
            roles.removeGrant(grantId);
            return null;
        });
    }

    private void validateAddition(long actor, long employeeId, GrantInput input) {
        Employee employee = employees.requireEmployee(employeeId);
        Role role = requireRole(input.roleId());
        if (employee.employmentStatus() != EmploymentStatus.ACTIVE || !role.enabled()) {
            throw ApiErrors.conflict("只可为在职员工分配已启用的角色");
        }
        validateGrant(input, role);
        access.guardRoles(actor, Set.of(role.id()));
        access.requireDelegable(actor, roles.findRolePermissions(role.id()));
        if (role.builtin()) {
            access.requireAdministrator(actor);
        }
    }

    private void validateRemoval(long actor, long employeeId, Grant grant) {
        Role role = requireRole(grant.roleId());
        access.requireDelegable(actor, roles.findRolePermissions(role.id()));
        if (role.builtin()) {
            access.requireAdministrator(actor);
        }
        if (role.administrator()) {
            access.protectLastAdministrator(employeeId);
            employees.requireOrdinaryMembership(employeeId);
        }
    }

    // 在组织写锁内预检完整差异，批量时所有人校验结束后再执行。
    Runnable planGrants(long actor, long id, RoleMode mode, Set<GrantInput> desired) {
        var additions = new LinkedHashSet<>(desired);
        var removals = new LinkedHashSet<Grant>();
        if (mode == RoleMode.REMOVE) additions.clear();
        for (var grant : roles.findGrants(id)) {
            var key = new GrantInput(grant.roleId(), grant.scopeType(), grant.departmentId());
            additions.remove(key);
            if ((mode == RoleMode.REPLACE && !desired.contains(key))
                    || (mode == RoleMode.REMOVE && desired.contains(key))) {
                validateRemoval(actor, id, grant);
                removals.add(grant);
            }
        }
        for (var key : additions) validateAddition(actor, id, key);
        if (additions.isEmpty() && removals.isEmpty()) return null;
        return () -> {
            for (var grant : removals) {
                if (requireRole(grant.roleId()).administrator()) access.protectLastAdministrator(id);
                roles.removeGrant(grant.id());
            }
            for (var key : additions) {
                roles.insertGrant(id, key.roleId(), key.scopeType(), key.departmentId(), actor);
            }
        };
    }

    private void validateGrant(GrantInput input, Role role) {
        if (input.scopeType() == ScopeType.COMPANY) {
            if (input.departmentId() != null) {
                throw ApiErrors.badRequest("全公司授权无需指定部门");
            }
        } else {
            if (input.departmentId() == null) {
                throw ApiErrors.badRequest("部门范围授权需要指定部门");
            }
            if (role.builtin()) {
                throw ApiErrors.badRequest("内置角色使用全公司范围");
            }
            departments.requireEnabled(input.departmentId());
        }
    }

    private Role requireRole(long id) {
        return roles.findRole(id).orElseThrow(() -> ApiErrors.notFound("角色不存在"));
    }

    private Grant requireGrant(long employeeId, long grantId) {
        return roles.findGrant(employeeId, grantId)
                .orElseThrow(() -> ApiErrors.notFound("员工角色分配不存在"));
    }

    private RoleDetail detail(long id) {
        Role role = requireRole(id);
        Set<String> permissions = role.administrator()
                ? roles.findPermissions().stream().map(Permission::code).collect(Collectors.toSet())
                : roles.findRolePermissions(id);
        return new RoleDetail(role, permissions);
    }

    private void validatePermissions(long actor, Set<String> permissionCodes) {
        if (!permissionCodes.isEmpty()) {
            long known = roles.countKnownPermissions(permissionCodes);
            if (known != permissionCodes.size()) {
                throw ApiErrors.badRequest("权限编码不存在");
            }
        }
        access.requireDelegable(actor, permissionCodes);
    }

    private void savePermissions(long id, Set<String> desired) {
        Set<String> current = roles.findRolePermissions(id);
        for (String code : current) {
            if (!desired.contains(code)) {
                roles.removePermission(id, code);
            }
        }
        for (String code : desired) {
            if (!current.contains(code)) {
                roles.insertPermission(id, code);
            }
        }
    }
}
