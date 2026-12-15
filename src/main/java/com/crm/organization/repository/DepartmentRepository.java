package com.crm.organization.repository;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.crm.organization.entity.DepartmentEntity;
import com.crm.organization.entity.EmployeeDepartmentEntity;
import com.crm.organization.entity.EmployeeEntity;
import com.crm.organization.entity.EmployeeRoleEntity;
import com.crm.organization.entity.RoleEntity;
import com.crm.organization.mapper.DepartmentMapper;
import com.crm.organization.mapper.EmployeeDepartmentMapper;
import com.crm.organization.mapper.EmployeeRoleMapper;
import com.crm.organization.mapper.RoleMapper;
import com.crm.organization.model.Department;
import com.crm.organization.model.EmployeeModels.EmploymentStatus;
import com.github.yulichang.wrapper.MPJLambdaWrapper;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public class DepartmentRepository {
    private final DepartmentMapper departments;
    private final EmployeeDepartmentMapper memberships;
    private final EmployeeRoleMapper grants;
    private final RoleMapper roles;

    DepartmentRepository(DepartmentMapper departments, EmployeeDepartmentMapper memberships,
                         EmployeeRoleMapper grants, RoleMapper roles) {
        this.departments = departments;
        this.memberships = memberships;
        this.grants = grants;
        this.roles = roles;
    }

    public List<Department> findAll() {
        var query = Wrappers.lambdaQuery(DepartmentEntity.class)
                .orderByAsc(DepartmentEntity::getSortOrder, DepartmentEntity::getId);
        return departments.selectList(query).stream().map(DepartmentEntity::toModel).toList();
    }

    public List<DepartmentLink> findEnabledLinks() {
        var query = Wrappers.lambdaQuery(DepartmentEntity.class)
                .select(DepartmentEntity::getId, DepartmentEntity::getParentId)
                .eq(DepartmentEntity::getEnabled, true);
        return departments.selectList(query).stream()
                .map(row -> new DepartmentLink(row.getId(), row.getParentId())).toList();
    }

    public Optional<Department> findById(long id) {
        return Optional.ofNullable(departments.selectById(id)).map(DepartmentEntity::toModel);
    }

    public long insert(Department department, long actor) {
        var row = new DepartmentEntity(department, actor);
        departments.insert(row);
        return row.getId();
    }

    public void update(Department department, long actor) {
        departments.update(Wrappers.lambdaUpdate(DepartmentEntity.class)
                .set(DepartmentEntity::getUpdatedBy, actor)
                .set(DepartmentEntity::getParentId, department.parentId())
                .set(DepartmentEntity::getCode, department.code())
                .set(DepartmentEntity::getName, department.name())
                .set(DepartmentEntity::getDescription, department.description())
                .set(DepartmentEntity::getEnabled, department.enabled())
                .set(DepartmentEntity::getSortOrder, department.sortOrder())
                .eq(DepartmentEntity::getId, department.id()));
    }

    public boolean hasChildren(long id) {
        return departments.exists(Wrappers.lambdaQuery(DepartmentEntity.class)
                .eq(DepartmentEntity::getParentId, id));
    }

    public boolean hasAssignments(long id) {
        return memberships.exists(Wrappers.lambdaQuery(EmployeeDepartmentEntity.class)
                        .eq(EmployeeDepartmentEntity::getDepartmentId, id))
                || roles.exists(Wrappers.lambdaQuery(RoleEntity.class)
                        .eq(RoleEntity::getDepartmentId, id))
                || grants.exists(Wrappers.lambdaQuery(EmployeeRoleEntity.class)
                        .eq(EmployeeRoleEntity::getDepartmentId, id));
    }

    public boolean delete(long id) {
        return departments.deleteById(id) == 1;
    }

    public boolean hasActiveReferences(long id) {
        return departments.exists(Wrappers.lambdaQuery(DepartmentEntity.class)
                        .eq(DepartmentEntity::getParentId, id).eq(DepartmentEntity::getEnabled, true))
                || memberships.selectJoinCount(new MPJLambdaWrapper<>(EmployeeDepartmentEntity.class)
                        .innerJoin(EmployeeEntity.class, EmployeeEntity::getId, EmployeeDepartmentEntity::getEmployeeId)
                        .eq(EmployeeDepartmentEntity::getDepartmentId, id)
                        .eq(EmployeeEntity::getEmploymentStatus, EmploymentStatus.ACTIVE)) > 0
                || grants.selectJoinCount(new MPJLambdaWrapper<>(EmployeeRoleEntity.class)
                        .innerJoin(EmployeeEntity.class, EmployeeEntity::getId, EmployeeRoleEntity::getEmployeeId)
                        .innerJoin(RoleEntity.class, RoleEntity::getId, EmployeeRoleEntity::getRoleId)
                        .eq(EmployeeRoleEntity::getDepartmentId, id)
                        .eq(EmployeeEntity::getEmploymentStatus, EmploymentStatus.ACTIVE)
                        .eq(RoleEntity::getEnabled, true)) > 0;
    }

    public record DepartmentLink(long id, Long parentId) {}
}
