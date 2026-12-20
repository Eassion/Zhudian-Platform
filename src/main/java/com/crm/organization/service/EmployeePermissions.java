package com.crm.organization.service;

import com.crm.common.exception.ApiErrors;
import com.crm.organization.repository.EmployeeRepository;
import com.crm.organization.repository.RoleRepository;
import com.crm.organization.service.EmployeeQueries.Ref;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

import static com.crm.organization.service.OrganizationAccess.*;

@Service
@Transactional(readOnly = true)
public class EmployeePermissions {
    private final JdbcClient jdbc;
    private final OrganizationAccess access;
    private final EmployeeRepository employees;
    private final RoleRepository roles;

    EmployeePermissions(JdbcClient jdbc, OrganizationAccess access, EmployeeRepository employees, RoleRepository roles) {
        this.jdbc = jdbc;
        this.access = access;
        this.employees = employees;
        this.roles = roles;
    }

    public record Role(long id, String code, String name, boolean enabled) {}
    public record Scope(String scopeType, Long departmentId, String departmentName) {}
    public record Permission(String code, String name, Set<Scope> scopes, Set<Ref> sourceRoles) {}
    public record Effective(long employeeId, String name, boolean isSuperAdmin, boolean accessEnabled,
                            String inactiveReason, List<Role> roles, Collection<Permission> permissions) {}
    public record PermissionScope(String permissionCode, String scopeType, Long departmentId) {}
    public record Me(long accountId, long employeeId, String employeeNo, String username, String name, String avatar,
                     Ref primaryDepartment, boolean isSuperAdmin, List<Role> roles, List<String> permissionCodes,
                     List<PermissionScope> permissionScopes) {}
    private record Identity(Long accountId, String employeeNo, String username, String name, String avatar, String reason) {}
    private record Source(String code, String name, long roleId, String roleName, String scopeType,
                          Long departmentId, String departmentName) {}

    public Me me(String login) {
        long id = access.employeeId(login);
        Identity user = identity(id);
        Effective effective = compute(id, user);
        Ref primary = employees.findMemberships(id).stream().filter(m -> m.primary())
                .map(m -> new Ref(m.departmentId(), m.departmentName())).findFirst().orElse(null);
        List<PermissionScope> scopes = new ArrayList<>();
        for (var permission : effective.permissions) {
            for (var scope : permission.scopes) {
                scopes.add(new PermissionScope(permission.code, scope.scopeType, scope.departmentId));
            }
        }
        return new Me(user.accountId, id, user.employeeNo, user.username, user.name, user.avatar, primary,
                effective.isSuperAdmin, effective.roles.stream().filter(Role::enabled).toList(),
                effective.permissions.stream().map(Permission::code).toList(), scopes);
    }

    public Effective effective(String login, long id) {
        long actor = access.employeeId(login);
        access.requireCompany(actor, ROLE_READ);
        employees.findVisibleById(id, access.scope(actor, EMPLOYEE_READ))
                .orElseThrow(() -> ApiErrors.notFound("员工不存在或不在可见范围内"));
        Identity user = identity(id);
        if (user.reason != null && !"NOT_EMPLOYED".equals(user.reason) && !access.hasCompany(actor, ACCOUNT_READ)) {
            return new Effective(id, user.name, false, false, "ACCOUNT_UNAVAILABLE", List.of(), List.of());
        }
        return compute(id, user);
    }

    private Identity identity(long id) {
        return jdbc.sql("""
                SELECT e.account_id,e.employee_no,a.login_name AS username,e.name,e.avatar,
                    CASE WHEN e.employment_status<>'ACTIVE' THEN 'NOT_EMPLOYED'
                         WHEN a.id IS NULL THEN 'NO_ACCOUNT'
                         WHEN a.status<>'ACTIVE' THEN a.status
                         WHEN NOT a.activated OR NULLIF(a.password_hash,'') IS NULL THEN 'PENDING'
                    END AS reason
                FROM org_employee e LEFT JOIN iam_account a ON a.id=e.account_id WHERE e.id=?
                """).param(id).query(Identity.class).single();
    }

    private Effective compute(long id, Identity user) {
        if (user.reason != null) return new Effective(id, user.name, false, false, user.reason, List.of(), List.of());
        boolean admin = roles.isActiveAdministrator(id);
        var assigned = jdbc.sql("""
                SELECT DISTINCT r.id,r.code,r.name,r.enabled FROM iam_employee_role g
                JOIN iam_role r ON r.id=g.role_id WHERE g.employee_id=? ORDER BY r.id
                """).param(id).query(Role.class).list();
        String adminQuery = """
                SELECT p.code,p.name,r.id AS role_id,r.name AS role_name,g.scope_type,
                       g.department_id,NULL AS department_name
                FROM iam_employee_role g JOIN iam_role r ON r.id=g.role_id CROSS JOIN iam_permission p
                WHERE g.employee_id=? AND r.is_builtin AND r.enabled AND r.code='ORG_ADMIN'
                      AND g.scope_type='COMPANY' ORDER BY p.code
                """;
        String ordinaryQuery = """
                SELECT p.code,p.name,r.id AS role_id,r.name AS role_name,g.scope_type,
                       g.department_id,d.name AS department_name
                FROM iam_employee_role g JOIN iam_role r ON r.id=g.role_id
                JOIN iam_role_permission rp ON rp.role_id=r.id JOIN iam_permission p ON p.code=rp.permission_code
                LEFT JOIN org_department d ON d.id=g.department_id
                WHERE g.employee_id=? AND r.enabled
                  AND (g.scope_type='COMPANY' OR (p.supports_department_scope AND d.enabled))
                ORDER BY p.code,r.id,g.id
                """;
        var sources = jdbc.sql(admin ? adminQuery : ordinaryQuery).param(id).query(Source.class).list();
        Map<String, Permission> merged = new LinkedHashMap<>();
        Scope company = new Scope("COMPANY", null, null);
        for (var row : sources) {
            var p = merged.computeIfAbsent(row.code,
                    code -> new Permission(code, row.name, new LinkedHashSet<>(), new LinkedHashSet<>()));
            p.sourceRoles.add(new Ref(row.roleId, row.roleName));
            if (p.scopes.contains(company)) continue;
            if (row.scopeType.equals("COMPANY")) p.scopes.clear();
            p.scopes.add(new Scope(row.scopeType, row.departmentId, row.departmentName));
        }
        return new Effective(id, user.name, admin, true, null, assigned, merged.values());
    }
}
