package com.crm.organization.repository;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.crm.common.exception.ApiErrors;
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
import com.crm.organization.model.RoleModels.BusinessOption;
import com.crm.organization.model.RoleModels.Grant;
import com.crm.organization.model.RoleModels.Permission;
import com.crm.organization.model.RoleModels.Role;
import com.crm.organization.model.RoleModels.RoleType;
import com.crm.organization.model.RoleModels.ScopeType;
import com.github.yulichang.wrapper.MPJLambdaWrapper;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.SQLException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static com.crm.organization.model.RoleModels.ADMIN_CODE;

@Repository
public class RoleRepository {
    private final JdbcClient jdbc;
    private final RoleMapper roles;
    private final PermissionMapper permissions;
    private final RolePermissionMapper rolePermissions;
    private final EmployeeRoleMapper grants;

    RoleRepository(RoleMapper roles, PermissionMapper permissions, RolePermissionMapper rolePermissions,
                   EmployeeRoleMapper grants, JdbcClient jdbc) {
        this.jdbc = jdbc;
        this.roles = roles;
        this.permissions = permissions;
        this.rolePermissions = rolePermissions;
        this.grants = grants;
    }

    public List<Role> findRoles(RoleType type, String keyword) {
        return roles.search(null, type == null ? null : type.value(), keyword).stream()
                .map(RoleEntity::toModel).toList();
    }

    public Optional<Role> findRole(long id) {
        return roles.search(id, null, null).stream().findFirst().map(RoleEntity::toModel);
    }

    public Role lockRole(long id) {
        jdbc.sql("SELECT id FROM iam_role WHERE id=? FOR UPDATE").param(id).query(Long.class)
                .optional().orElseThrow(() -> ApiErrors.notFound("角色不存在"));
        return findRole(id).orElseThrow();
    }

    public List<BusinessOption> businessOptions() {
        // 项目成员是子对象。增加候选时也要增加引用检查，不能套用权限组的顶层对象筛选。
        return jdbc.sql("""
                SELECT code, name FROM sys_object
                WHERE code='project3X__bm' AND table_name='crm_project_member' AND parent_code='project3X'
                ORDER BY name, code
                """).query(BusinessOption.class).list();
    }

    public String nextCode() {
        long value = jdbc.sql("SELECT last_number FROM iam_role_code_sequence WHERE id=1 FOR UPDATE")
                .query(Long.class).single();
        String code;
        do {
            value = Math.incrementExact(value);
            code = "roleApi" + value;
        } while (jdbc.sql("SELECT EXISTS(SELECT 1 FROM iam_role WHERE code=?)").param(code)
                .query(Boolean.class).single());
        jdbc.sql("UPDATE iam_role_code_sequence SET last_number=? WHERE id=1").param(value).update();
        return code;
    }

    public long insertRole(String code, String name, String description, RoleType type, String businessCode,
                           boolean enabled, long actor) {
        var role = new RoleEntity(code, name, description, type, businessCode, enabled, actor);
        try {
            roles.insert(role);
        } catch (DuplicateKeyException ex) {
            if (ex.getMostSpecificCause().getMessage().contains("uq_iam_role_code")) {
                throw ApiErrors.conflict("角色 API 名称已存在，请修改后重试");
            }
            throw ex;
        }
        return role.getId();
    }

    // PATCH 未提交的列不进入 SET。PUT 始终写入描述和启用状态，包括只改权限的情况。
    public void updateRole(long id, long version, String name, boolean writeDescription, String description,
                           Boolean enabled, long actor) {
        int changed = roles.update(Wrappers.lambdaUpdate(RoleEntity.class)
                .set(RoleEntity::getUpdatedBy, actor)
                .set(name != null, RoleEntity::getName, name)
                .set(writeDescription, RoleEntity::getDescription, description)
                .set(enabled != null, RoleEntity::getEnabled, enabled)
                .setSql("version=version+1")
                .eq(RoleEntity::getId, id).eq(RoleEntity::getVersion, version)
                .eq(RoleEntity::getBuiltin, false).eq(RoleEntity::getSystemPreset, false));
        if (changed != 1) throw ApiErrors.conflict("角色已被其他管理员修改，请刷新后重试");
    }

    public void deleteRole(long id) {
        if (jdbc.sql("SELECT EXISTS(SELECT 1 FROM iam_employee_role WHERE role_id=?)")
                .param(id).query(Boolean.class).single()) {
            throw ApiErrors.conflict("该角色已分配给员工，请先解除角色分配");
        }
        if (jdbc.sql("SELECT EXISTS(SELECT 1 FROM crm_project_member WHERE business_roles_bm_id=?)")
                .param(id).query(Boolean.class).single()) {
            throw ApiErrors.conflict("该角色已被项目成员引用，请先调整项目成员的业务角色");
        }
        if (jdbc.sql("SELECT EXISTS(SELECT 1 FROM iam_group_member WHERE role_id=?)")
                .param(id).query(Boolean.class).single()) {
            throw ApiErrors.conflict("该角色已加入权限组，请先解除权限组关联");
        }
        rolePermissions.delete(Wrappers.lambdaQuery(RolePermissionEntity.class)
                .eq(RolePermissionEntity::getRoleId, id));
        // iam_role_follow_up 随角色行级联删除，其他表的限制性外键保留为最后一道检查。
        try {
            if (roles.deleteById(id) != 1) throw ApiErrors.conflict("角色已发生变更，请刷新后重试");
        } catch (DataIntegrityViolationException ex) {
            if (ex.getMostSpecificCause() instanceof SQLException error && error.getErrorCode() == 1451) {
                throw ApiErrors.conflict("该角色仍被其他业务数据引用，无法删除");
            }
            throw ex;
        }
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
