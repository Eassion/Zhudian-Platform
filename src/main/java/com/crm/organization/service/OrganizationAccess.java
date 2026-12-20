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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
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

    OrganizationAccess(RoleRepository roles, AccountRepository accounts, DepartmentRepository departments) {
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
        if (!trees.isEmpty()) {
            var children = new HashMap<Long, List<Long>>();
            for (DepartmentLink row : departments.findEnabledLinks()) {
                children.computeIfAbsent(row.parentId(), ignored -> new ArrayList<>()).add(row.id());
            }
            var visited = new HashSet<Long>();
            while (!trees.isEmpty()) {
                long departmentId = trees.remove();
                if (visited.add(departmentId)) {
                    trees.addAll(children.getOrDefault(departmentId, List.of()));
                }
            }
            allowed.addAll(visited);
        }
        return new DepartmentScope(false, Set.copyOf(allowed));
    }

}
