package com.crm.organization.service;

import com.crm.common.exception.ApiErrors;
import com.crm.organization.model.DepartmentScope;
import com.crm.organization.model.RoleModels.ScopeType;
import com.crm.organization.repository.AccountRepository;
import com.crm.organization.repository.DepartmentRepository;
import com.crm.organization.repository.DepartmentRepository.DepartmentLink;
import com.crm.organization.repository.RoleRepository;
import com.crm.organization.repository.RoleRepository.GrantScope;
import org.springframework.stereotype.Component;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Component
public class OrganizationAccess {
    static final String DEPARTMENT_READ = "org.department.read";
    static final String DEPARTMENT_MANAGE = "org.department.manage";
    static final String EMPLOYEE_READ = "org.employee.read";
    static final String EMPLOYEE_MANAGE = "org.employee.manage";
    static final String ACCOUNT_READ = "org.account.read";
    static final String ACCOUNT_MANAGE = "org.account.manage";
    static final String FINANCE_READ = "org.employee.finance.read";
    static final String FINANCE_MANAGE = "org.employee.finance.manage";
    static final String ROLE_READ = "org.role.read";
    static final String ROLE_MANAGE = "org.role.manage";
    static final String ROLE_ASSIGN = "org.role.assign";

    private final RoleRepository roles;
    private final AccountRepository accounts;
    private final DepartmentRepository departments;
    private final JdbcClient jdbc;

    OrganizationAccess(RoleRepository roles, AccountRepository accounts, DepartmentRepository departments, JdbcClient jdbc) {
        this.jdbc = jdbc;
        this.roles = roles;
        this.accounts = accounts;
        this.departments = departments;
    }

    long employeeId(String loginName) {
        return accounts.findActiveEmployeeId(loginName)
                .orElseThrow(() -> ApiErrors.forbidden("账号没有有效的员工身份"));
    }

    boolean hasCompany(long employeeId, String permission) {
        return roles.isActiveAdministrator(employeeId) || roles.findCompanyPermissions(employeeId).contains(permission);
    }

    void requireCompany(long employeeId, String permission) {
        if (!hasCompany(employeeId, permission)) {
            throw ApiErrors.forbidden("缺少全公司权限 " + permission);
        }
    }

    void requireDelegable(long employeeId, Set<String> permissions) {
        if (!roles.isActiveAdministrator(employeeId) && !roles.findCompanyPermissions(employeeId).containsAll(permissions)) {
            throw ApiErrors.forbidden("只能管理自己拥有的全公司权限");
        }
    }

    void requireAdministrator(long employeeId) {
        if (!roles.isActiveAdministrator(employeeId)) {
            throw ApiErrors.forbidden("此操作需要超级管理员权限");
        }
    }

    // 组织接口也可能改变业务数据的可见范围。新增业务授权与直接配置组使用相同的管理门槛。
    private void guardGroups(long actor, Set<Long> ids, String condition) {
        if (ids.isEmpty()) return;
        boolean affected = jdbc.sql("""
                SELECT EXISTS(SELECT 1 FROM iam_group_member m
                    JOIN iam_permission_group g ON g.id=m.group_id AND g.enabled
                    JOIN iam_group_action a ON a.group_id=g.id
                    JOIN iam_group_object o ON o.group_id=g.id AND o.object_code=a.object_code
                    WHERE
                """ + condition + ")").param("ids", ids).query(Boolean.class).single();
        if (affected) requireAdministrator(actor);
    }

    void guardRoles(long actor, Set<Long> roles) {
        guardGroups(actor, roles, "m.role_id IN (:ids)");
    }

    void guardDepartments(long actor, Set<Long> additions) {
        guardGroups(actor, additions, "m.department_id IN (:ids)");
    }

    void guardEmployeeGroups(long actor, Set<Long> employees, boolean primaryChange) {
        String scopes = primaryChange ? " AND COALESCE(a.scope_type,o.scope_type) IN ('DEPARTMENT','DEPARTMENT_TREE')" : "";
        guardGroups(actor, employees, """
                (m.employee_id IN (:ids)
                 OR m.department_id IN (SELECT department_id FROM org_employee_department WHERE employee_id IN (:ids))
                 OR m.role_id IN (SELECT role_id FROM iam_employee_role WHERE employee_id IN (:ids)))
                """ + scopes);
    }

    // 只核对移动后新进入的上级范围，避免不相关的树形授权阻断全公司的部门调整。
    void guardTreeChange(long actor, Long previous, Long target) {
        if (target == null || roles.isActiveAdministrator(actor)) return;
        var parents = new HashMap<Long,Long>();
        for (var link : departments.findEnabledLinks()) parents.put(link.id(), link.parentId());
        Set<Long> added = ancestors(target, parents);
        added.removeAll(ancestors(previous, parents));
        guardGroups(actor, added, """
                (COALESCE(a.scope_type,o.scope_type)='CUSTOM_TREE' AND a.department_id IN (:ids))
                OR EXISTS(SELECT 1 FROM iam_employee_role r WHERE r.role_id=m.role_id
                          AND r.scope_type='DEPARTMENT_TREE' AND r.department_id IN (:ids))
                OR (COALESCE(a.scope_type,o.scope_type)='DEPARTMENT_TREE' AND EXISTS(
                    SELECT 1 FROM org_employee_department p
                    WHERE p.is_primary AND p.department_id IN (:ids)
                      AND (p.employee_id=m.employee_id OR EXISTS(
                          SELECT 1 FROM org_employee_department d
                          WHERE d.employee_id=p.employee_id AND d.department_id=m.department_id)
                          OR EXISTS(SELECT 1 FROM iam_employee_role r
                          WHERE r.employee_id=p.employee_id AND r.role_id=m.role_id))))
                """);
    }

    private Set<Long> ancestors(Long id, Map<Long,Long> parents) {
        Set<Long> ids = new HashSet<>();
        while (id != null && ids.add(id)) id = parents.get(id);
        return ids;
    }

    void protectLastAdministrator(long employeeId) {
        if (roles.isActiveAdministrator(employeeId) && !roles.hasOtherActiveAdministrator(employeeId)) {
            throw ApiErrors.conflict("必须保留至少一名可登录的超级管理员");
        }
    }

    DepartmentScope scope(long employeeId, String permission) {
        if (roles.isActiveAdministrator(employeeId)) {
            return new DepartmentScope(true, Set.of());
        }
        List<GrantScope> grants = roles.findEffectiveScopes(employeeId, permission);
        if (grants.isEmpty()) {
            throw ApiErrors.forbidden("缺少权限 " + permission);
        }
        if (grants.stream().anyMatch(grant -> grant.scopeType() == ScopeType.COMPANY)) {
            return new DepartmentScope(true, Set.of());
        }

        var allowed = new HashSet<Long>();
        var trees = new ArrayDeque<Long>();
        for (GrantScope grant : grants) {
            if (grant.scopeType() == ScopeType.DEPARTMENT_TREE) {
                trees.add(grant.departmentId());
            } else {
                allowed.add(grant.departmentId());
            }
        }
        if (!trees.isEmpty()) allowed.addAll(descendants(trees, enabledTree()));
        return new DepartmentScope(false, Set.copyOf(allowed));
    }

    Map<Long,List<Long>> enabledTree() {
        var children = new HashMap<Long,List<Long>>();
        var links = departments.findEnabledLinks();
        for (DepartmentLink row : links) children.put(row.id(), new ArrayList<>());
        for (DepartmentLink row : links) {
            if (children.containsKey(row.parentId())) children.get(row.parentId()).add(row.id());
        }
        return children;
    }

    static Set<Long> descendants(ArrayDeque<Long> queue, Map<Long,List<Long>> children) {
        var visited = new HashSet<Long>();
        while (!queue.isEmpty()) {
            long id = queue.remove();
            if (children.containsKey(id) && visited.add(id)) queue.addAll(children.get(id));
        }
        return visited;
    }
}
