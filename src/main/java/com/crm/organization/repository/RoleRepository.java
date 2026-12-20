package com.crm.organization.repository;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.crm.organization.entity.AccountEntity;
import com.crm.organization.entity.DepartmentEntity;
import com.crm.organization.entity.EmployeeEntity;
import com.crm.organization.entity.EmployeeRoleEntity;
import com.crm.organization.entity.PermissionEntity;
import com.crm.organization.entity.RoleEntity;
import com.crm.organization.entity.RolePermissionEntity;
import com.crm.organization.mapper.EmployeeRoleMapper;
import com.crm.organization.mapper.PermissionMapper;
import com.crm.organization.mapper.RoleMapper;
import com.crm.organization.mapper.RolePermissionMapper;
import com.crm.organization.model.EmployeeModels.AccountStatus;
import com.crm.organization.model.EmployeeModels.EmploymentStatus;
import com.crm.organization.model.RoleModels.Grant;
import com.crm.organization.model.RoleModels.Permission;
import com.crm.organization.model.RoleModels.Role;
import com.crm.organization.model.RoleModels.ScopeType;
import com.github.yulichang.wrapper.MPJLambdaWrapper;
import org.springframework.stereotype.Repository;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static com.crm.organization.model.RoleModels.ADMIN_CODE;

@Repository
public class RoleRepository {
    private final RoleMapper roles;
    private final PermissionMapper permissions;
    private final RolePermissionMapper rolePermissions;
    private final EmployeeRoleMapper grants;

    RoleRepository(RoleMapper roles, PermissionMapper permissions, RolePermissionMapper rolePermissions,
                   EmployeeRoleMapper grants) {
        this.roles = roles;
        this.permissions = permissions;
        this.rolePermissions = rolePermissions;
        this.grants = grants;
    }

    public List<Role> findRoles() {
        var query = Wrappers.lambdaQuery(RoleEntity.class)
                .orderByDesc(RoleEntity::getBuiltin).orderByAsc(RoleEntity::getId);
        return roles.selectList(query).stream().map(RoleEntity::toModel).toList();
    }

    public Optional<Role> findRole(long id) {
        return Optional.ofNullable(roles.selectById(id)).map(RoleEntity::toModel);
    }

    public long insertRole(String code, String name, String description, boolean builtin, boolean enabled, long actor) {
        var role = new RoleEntity(code, name, description, builtin, enabled, actor);
        roles.insert(role);
        return role.getId();
    }

    public void updateRole(long id, String name, String description, boolean enabled, long actor) {
        roles.update(Wrappers.lambdaUpdate(RoleEntity.class)
                .set(RoleEntity::getUpdatedBy, actor)
                .set(RoleEntity::getName, name).set(RoleEntity::getDescription, description)
                .set(RoleEntity::getEnabled, enabled).eq(RoleEntity::getId, id));
    }

    public List<Permission> findPermissions() {
        return permissions.selectList(Wrappers.lambdaQuery(PermissionEntity.class).orderByAsc(PermissionEntity::getCode))
                .stream().map(PermissionEntity::toModel).toList();
    }

    public long countKnownPermissions(Set<String> codes) {
        return permissions.selectCount(Wrappers.lambdaQuery(PermissionEntity.class).in(PermissionEntity::getCode, codes));
    }

    public Set<String> findRolePermissions(long roleId) {
        return findRolePermissions(Set.of(roleId));
    }

    public Set<String> findRolePermissions(Set<Long> roleIds) {
        if (roleIds.isEmpty()) return Set.of();
        var query = Wrappers.lambdaQuery(RolePermissionEntity.class)
                .select(RolePermissionEntity::getPermissionCode)
                .in(RolePermissionEntity::getRoleId, roleIds)
                .orderByAsc(RolePermissionEntity::getPermissionCode);
        var codes = new LinkedHashSet<String>();
        rolePermissions.selectList(query).forEach(row -> codes.add(row.getPermissionCode()));
        return codes;
    }

    public void insertPermission(long roleId, String code) {
        rolePermissions.insert(new RolePermissionEntity(roleId, code));
    }

    public void removePermission(long roleId, String code) {
        rolePermissions.delete(Wrappers.lambdaQuery(RolePermissionEntity.class)
                .eq(RolePermissionEntity::getRoleId, roleId).eq(RolePermissionEntity::getPermissionCode, code));
    }

    public List<Grant> findGrants(long employeeId) {
        return grants.selectJoinList(EmployeeRoleEntity.class, grantQuery(employeeId).orderByAsc(EmployeeRoleEntity::getId))
                .stream().map(EmployeeRoleEntity::toModel).toList();
    }

    public Optional<Grant> findGrant(long employeeId, long grantId) {
        var query = grantQuery(employeeId).eq(EmployeeRoleEntity::getId, grantId);
        return Optional.ofNullable(grants.selectJoinOne(EmployeeRoleEntity.class, query))
                .map(EmployeeRoleEntity::toModel);
    }

    public long insertGrant(long employeeId, long roleId, ScopeType scope, Long departmentId, Long grantedBy) {
        var grant = new EmployeeRoleEntity(employeeId, roleId, scope, departmentId, grantedBy);
        grants.insert(grant);
        return grant.getId();
    }

    public void removeGrant(long grantId) {
        grants.deleteById(grantId);
    }

    public Set<String> findAssignedPermissions(long employeeId) {
        return findEmployeePermissions(employeeId, false);
    }

    public Set<String> findCompanyPermissions(long employeeId) {
        return findEmployeePermissions(employeeId, true);
    }

    public long lockAdministratorRole() {
        RoleEntity role = roles.selectOne(Wrappers.lambdaQuery(RoleEntity.class)
                .select(RoleEntity::getId)
                .eq(RoleEntity::getCode, ADMIN_CODE)
                .eq(RoleEntity::getBuiltin, true)
                .eq(RoleEntity::getEnabled, true)
                .last("FOR UPDATE"));
        if (role == null) {
            throw new IllegalStateException("缺少启用的内置超级管理员角色，请检查数据库初始化");
        }
        return role.getId();
    }

    // 账号冻结、员工离职时仍保留角色关系，但不计入可登录的超管。
    public boolean hasAdministratorGrant(long employeeId) {
        return grants.selectJoinCount(administratorGrants()
                .eq(EmployeeRoleEntity::getEmployeeId, employeeId)) > 0;
    }

    public boolean hasAnyAdministratorGrant(Set<Long> employeeIds) {
        return !employeeIds.isEmpty() && grants.selectJoinCount(administratorGrants()
                .in(EmployeeRoleEntity::getEmployeeId, employeeIds)) > 0;
    }

    public boolean isActiveAdministrator(long employeeId) {
        return grants.selectJoinCount(activeAdministrators()
                .eq(EmployeeRoleEntity::getEmployeeId, employeeId)) > 0;
    }

    public boolean hasOtherActiveAdministrator(long employeeId) {
        return grants.selectJoinCount(activeAdministrators()
                .ne(EmployeeRoleEntity::getEmployeeId, employeeId)) > 0;
    }

    private MPJLambdaWrapper<EmployeeRoleEntity> administratorGrants() {
        return new MPJLambdaWrapper<>(EmployeeRoleEntity.class)
                .innerJoin(RoleEntity.class, RoleEntity::getId, EmployeeRoleEntity::getRoleId)
                .eq(RoleEntity::getBuiltin, true)
                .eq(RoleEntity::getEnabled, true)
                .eq(RoleEntity::getCode, ADMIN_CODE)
                .eq(EmployeeRoleEntity::getScopeType, ScopeType.COMPANY)
                .isNull(EmployeeRoleEntity::getDepartmentId);
    }

    private MPJLambdaWrapper<EmployeeRoleEntity> activeAdministrators() {
        return administratorGrants()
                .innerJoin(EmployeeEntity.class, EmployeeEntity::getId, EmployeeRoleEntity::getEmployeeId)
                .innerJoin(AccountEntity.class, AccountEntity::getId, EmployeeEntity::getAccountId)
                .eq(EmployeeEntity::getEmploymentStatus, EmploymentStatus.ACTIVE)
                .eq(AccountEntity::getStatus, AccountStatus.ACTIVE)
                .eq(AccountEntity::getActivated, true)
                .isNotNull(AccountEntity::getPasswordHash)
                .ne(AccountEntity::getPasswordHash, "");
    }

    public List<GrantScope> findEffectiveScopes(long employeeId, String permissionCode) {
        var query = new MPJLambdaWrapper<>(EmployeeRoleEntity.class)
                .select(EmployeeRoleEntity::getScopeType, EmployeeRoleEntity::getDepartmentId)
                .innerJoin(RoleEntity.class, RoleEntity::getId, EmployeeRoleEntity::getRoleId)
                .innerJoin(RolePermissionEntity.class, RolePermissionEntity::getRoleId, EmployeeRoleEntity::getRoleId)
                .innerJoin(PermissionEntity.class, PermissionEntity::getCode, RolePermissionEntity::getPermissionCode)
                .leftJoin(DepartmentEntity.class, DepartmentEntity::getId, EmployeeRoleEntity::getDepartmentId)
                .eq(EmployeeRoleEntity::getEmployeeId, employeeId)
                .eq(RoleEntity::getEnabled, true)
                .eq(RolePermissionEntity::getPermissionCode, permissionCode)
                .and(scope -> scope.eq(EmployeeRoleEntity::getScopeType, ScopeType.COMPANY)
                        .or(department -> department.eq(PermissionEntity::getSupportsDepartmentScope, true)
                                .eq(DepartmentEntity::getEnabled, true)));
        return grants.selectJoinList(EmployeeRoleEntity.class, query).stream()
                .map(grant -> new GrantScope(grant.getScopeType(), grant.getDepartmentId())).toList();
    }

    private MPJLambdaWrapper<EmployeeRoleEntity> grantQuery(long employeeId) {
        return new MPJLambdaWrapper<>(EmployeeRoleEntity.class).selectAll()
                .selectAs(RoleEntity::getName, EmployeeRoleEntity::getRoleName)
                .innerJoin(RoleEntity.class, RoleEntity::getId, EmployeeRoleEntity::getRoleId)
                .eq(EmployeeRoleEntity::getEmployeeId, employeeId);
    }

    private Set<String> findEmployeePermissions(long employeeId, boolean companyOnly) {
        var query = new MPJLambdaWrapper<>(RolePermissionEntity.class).distinct()
                .select(RolePermissionEntity::getPermissionCode)
                .innerJoin(EmployeeRoleEntity.class, EmployeeRoleEntity::getRoleId, RolePermissionEntity::getRoleId)
                .eq(EmployeeRoleEntity::getEmployeeId, employeeId);
        if (companyOnly) {
            query.innerJoin(RoleEntity.class, RoleEntity::getId, RolePermissionEntity::getRoleId)
                    .eq(EmployeeRoleEntity::getScopeType, ScopeType.COMPANY)
                    .eq(RoleEntity::getEnabled, true);
        }
        var codes = new LinkedHashSet<String>();
        rolePermissions.selectJoinList(RolePermissionEntity.class, query).forEach(row -> codes.add(row.getPermissionCode()));
        return codes;
    }

    public record GrantScope(ScopeType scopeType, Long departmentId) {}
}
