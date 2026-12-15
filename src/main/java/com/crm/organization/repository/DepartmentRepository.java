package com.crm.organization.repository;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.crm.organization.entity.DepartmentEntity;
import com.crm.organization.mapper.DepartmentMapper;
import com.crm.organization.model.Department;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public class DepartmentRepository {
    private final DepartmentMapper departments;

    DepartmentRepository(DepartmentMapper departments) {
        this.departments = departments;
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

    public int lastOrder(Long parent) {
        var last = departments.selectOne(Wrappers.lambdaQuery(DepartmentEntity.class)
                .select(DepartmentEntity::getSortOrder)
                .eq(parent != null, DepartmentEntity::getParentId, parent)
                .isNull(parent == null, DepartmentEntity::getParentId)
                .orderByDesc(DepartmentEntity::getSortOrder)
                .last("LIMIT 1"));
        return last == null ? 0 : last.getSortOrder();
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
                .set(DepartmentEntity::getDeptType, department.deptType())
                .set(DepartmentEntity::getCode, department.code())
                .set(DepartmentEntity::getName, department.name())
                .set(DepartmentEntity::getDescription, department.description())
                .set(DepartmentEntity::getEnabled, department.enabled())
                .set(DepartmentEntity::getSortOrder, department.sortOrder())
                .eq(DepartmentEntity::getId, department.id()));
    }

    public void reorder(long id, int order, long actor) {
        departments.update(Wrappers.lambdaUpdate(DepartmentEntity.class)
                .set(DepartmentEntity::getUpdatedBy, actor)
                .set(DepartmentEntity::getSortOrder, order)
                .eq(DepartmentEntity::getId, id));
    }

    public boolean delete(long id) {
        return departments.deleteById(id) == 1;
    }

    public record DepartmentLink(long id, Long parentId) {}
}
