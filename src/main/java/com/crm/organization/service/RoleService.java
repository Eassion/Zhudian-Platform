package com.crm.organization.service;

import com.crm.common.exception.ApiErrors;
import com.crm.organization.dto.EmployeeRequests.RoleMode;
import com.crm.organization.dto.RoleRequests.CreateInput;
import com.crm.organization.dto.RoleRequests.GrantInput;
import com.crm.organization.dto.RoleRequests.PatchInput;
import com.crm.organization.dto.RoleRequests.RoleInput;
import com.crm.organization.model.EmployeeModels.Employee;
import com.crm.organization.model.EmployeeModels.EmploymentStatus;
import com.crm.organization.repository.RoleRepository;
import com.crm.organization.vo.RoleDetail;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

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
    public List<Role> list(String login, String roleType, String keyword) {
        access.requireCompany(access.employeeId(login), ROLE_READ);
        String search = keyword == null ? "" : keyword.strip();
        if (search.codePointCount(0, search.length()) > 128) throw ApiErrors.badRequest("搜索关键词过长");
        return roles.findRoles(roleType == null ? null : parseType(roleType), search.isEmpty() ? null : search);
    }

    @Transactional(readOnly = true)
    public List<BusinessOption> businessOptions(String login) {
        manager(login);
        return roles.businessOptions();
    }

    public SuggestedCode suggestCode(String login) {
        return writes.run(() -> {
            manager(login);
            return new SuggestedCode(roles.nextCode());
        });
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

    public RoleDetail create(String login, CreateInput input) {
        return writes.run(() -> {
            long actor = manager(login);
            if (input.copyFromRoleId != null) {
                access.requireCompany(actor, ROLE_READ);
                requireRole(input.copyFromRoleId);
            }
            String code = checkedCode(input.code);
            if (ADMIN_CODE.equals(code)) throw ApiErrors.conflict("该角色编码由系统保留");
            boolean legacy = input.legacy();
            String name = checkedName(input.name, null, legacy ? 128 : 10);
            RoleType type = input.roleType == null ? RoleType.STANDARD : parseType(input.roleType);
            String businessCode = input.businessCode();
            if (type == RoleType.BUSINESS) {
                if (roles.businessOptions().stream().noneMatch(option -> option.code().equals(businessCode))) {
                    throw ApiErrors.badRequest("请选择有效的关联业务");
                }
            } else if (businessCode != null) {
                throw ApiErrors.badRequest("标准角色不能关联业务");
            }
            if (legacy) {
                validatePermissions(actor, input.permissionCodes);
            } else {
                if (Boolean.FALSE.equals(input.enabled)) throw ApiErrors.badRequest("新建角色必须启用");
                if (input.permissionCodes != null && !input.permissionCodes.isEmpty()) {
                    throw ApiErrors.badRequest("基本信息创建和复制不能分配权限点");
                }
            }
            long id = roles.insertRole(code, name, input.description, type, businessCode,
                    !Boolean.FALSE.equals(input.enabled), actor);
            if (legacy) savePermissions(id, input.permissionCodes);
            return detail(id);
        });
    }

    public RoleDetail patch(String login, long id, PatchInput input) {
        return writes.runIdentityChange(() -> {
            long actor = manager(login);
            if (input.name == null && !input.hasDescription()) throw ApiErrors.badRequest("请提交角色名称或描述");
            Role role = editable(actor, id);
            String name = input.name == null ? null : checkedName(input.name, role.name(), 10);
            roles.updateRole(id, version(input.version), name, input.hasDescription(), input.description(), null, actor);
            return detail(id);
        });
    }

    public void delete(String login, long id) {
        writes.runIdentityChange(() -> {
            long actor = manager(login);
            editable(actor, id);
            roles.deleteRole(id);
            return null;
        });
    }

    // 完整更新仍按差异同步权限点，旧客户端可不传版本。
    public RoleDetail update(String login, long id, RoleInput input) {
        return writes.runIdentityChange(() -> {
            long actor = manager(login);
            Role role = editable(actor, id);
            if (!role.code().equals(checkedCode(input.code()))) {
                throw ApiErrors.conflict("角色编码创建后不能修改");
            }
            validatePermissions(actor, input.permissionCodes());
            boolean enabled = input.enabled() == null ? role.enabled() : input.enabled();
            if (enabled && !role.enabled()) access.guardRoles(actor, Set.of(id));
            long expected = version(input.version() == null ? role.version() : input.version());
            roles.updateRole(id, expected, checkedName(input.name(), role.name(), 10), true,
                    input.description(), enabled, actor);
            savePermissions(id, input.permissionCodes());
            return detail(id);
        });
    }

    private long manager(String login) {
        long actor = access.employeeId(login);
        access.requireCompany(actor, ROLE_MANAGE);
        return actor;
    }

    private Role editable(long actor, long id) {
        Role role = roles.lockRole(id);
        if (role.builtin() || role.isSys() || ADMIN_CODE.equals(role.code())) {
            throw ApiErrors.conflict("内置角色和系统预置角色由系统维护");
        }
        access.requireDelegable(actor, roles.findRolePermissions(id));
        return role;
    }

    private static RoleType parseType(String value) {
        try {
            return RoleType.valueOf(value);
        } catch (IllegalArgumentException ex) {
            throw ApiErrors.badRequest("角色类型必须为 STANDARD 或 BUSINESS");
        }
    }

    private static long version(String value) {
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException ex) {
            throw ApiErrors.badRequest("角色版本无效");
        }
    }

    private static String checkedName(String value, String original, int limit) {
        String name = value.strip();
        if (value.equals(original) || name.equals(original)) return original;
        if (name.isEmpty() || name.codePointCount(0, name.length()) > limit) {
            throw ApiErrors.badRequest("角色名称不能为空且不能超过 " + limit + " 个字");
        }
        return name;
    }

    private static String checkedCode(String value) {
        String code = value.strip();
        if (code.isEmpty() || code.codePointCount(0, code.length()) > 64) {
            throw ApiErrors.badRequest("角色 API 名称不能为空且不能超过 64 个字符");
        }
        return code;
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
