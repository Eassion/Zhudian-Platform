package com.crm.organization.service;

import com.crm.common.exception.ApiErrors;
import com.crm.organization.dto.DepartmentInput;
import com.crm.organization.model.Department;
import com.crm.organization.repository.DepartmentRepository;
import com.crm.organization.vo.DepartmentNode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

import static com.crm.organization.service.OrganizationAccess.DEPARTMENT_MANAGE;
import static com.crm.organization.service.OrganizationAccess.DEPARTMENT_READ;

@Service
public class DepartmentService {
    private final DepartmentRepository departments;
    private final OrganizationAccess access;
    private final OrganizationWrites writes;

    DepartmentService(DepartmentRepository departments, OrganizationAccess access, OrganizationWrites writes) {
        this.departments = departments;
        this.access = access;
        this.writes = writes;
    }

    // 按查看权限和启用状态筛选部门，再根据上级关系组装成树。
    @Transactional(readOnly = true)
    public List<DepartmentNode> tree(String login, boolean includeDisabled) {
        var scope = access.scope(access.employeeId(login), DEPARTMENT_READ);
        var nodes = new LinkedHashMap<Long, DepartmentNode>();
        for (Department department : departments.findAll()) {
            if (scope.includes(department.id()) && (includeDisabled || department.enabled())) {
                nodes.put(department.id(), new DepartmentNode(department, new ArrayList<>()));
            }
        }
        var roots = new ArrayList<DepartmentNode>();
        for (DepartmentNode node : nodes.values()) {
            DepartmentNode parent = nodes.get(node.department().parentId());
            if (parent == null) {
                roots.add(node);
            } else {
                parent.children().add(node);
            }
        }
        return roots;
    }

    // 校验部门是否在登录人的可见范围内，再读取详情。
    @Transactional(readOnly = true)
    public Department get(String login, long id) {
        var scope = access.scope(access.employeeId(login), DEPARTMENT_READ);
        if (!scope.includes(id)) {
            throw ApiErrors.notFound("部门不存在或不在可见范围内");
        }
        return requireDepartment(id);
    }

    // 校验部门管理权限和上级部门后，创建并返回部门。
    public Department create(String login, DepartmentInput input) {
        return writes.run(() -> {
            long actor = access.employeeId(login);
            access.requireCompany(actor, DEPARTMENT_MANAGE);
            boolean enabled = input.enabled() == null || input.enabled();
            validateParent(input.parentId(), enabled);
            long id = departments.insert(toDepartment(0, input, enabled, 0), actor);
            return requireDepartment(id);
        });
    }

    // 校验上级关系、循环引用和停用条件后更新部门。
    public Department update(String login, long id, DepartmentInput input) {
        return writes.run(() -> {
            long actor = access.employeeId(login);
            access.requireCompany(actor, DEPARTMENT_MANAGE);
            Department current = requireDepartment(id);
            boolean enabled = input.enabled() == null ? current.enabled() : input.enabled();
            validateParent(input.parentId(), enabled);
            HierarchyChecks.checkHierarchy(id, input.parentId(), parent -> requireDepartment(parent).parentId());
            validateDisable(id, current.enabled(), enabled);
            departments.update(toDepartment(id, input, enabled, current.sortOrder()), actor);
            return requireDepartment(id);
        });
    }

    public void delete(String login, long id) {
        writes.run(() -> {
            access.requireCompany(access.employeeId(login), DEPARTMENT_MANAGE);
            if (departments.hasChildren(id)) {
                throw ApiErrors.conflict("该部门存在子部门，无法删除");
            }
            if (departments.hasAssignments(id)) {
                throw ApiErrors.conflict("请先处理该部门的员工任职、所属角色和角色授权");
            }
            if (!departments.delete(id)) {
                throw ApiErrors.notFound("部门不存在");
            }
            return null;
        });
    }

    Department requireDepartment(long id) {
        return departments.findById(id).orElseThrow(() -> ApiErrors.notFound("部门不存在"));
    }

    void requireEnabled(long id) {
        if (!requireDepartment(id).enabled()) {
            throw ApiErrors.conflict("请选用已启用的部门");
        }
    }

    private void validateParent(Long parentId, boolean enabled) {
        if (parentId != null && !requireDepartment(parentId).enabled() && enabled) {
            throw ApiErrors.conflict("启用的部门必须挂在启用的上级部门下");
        }
    }

    private void validateDisable(long id, boolean wasEnabled, boolean enabled) {
        if (!wasEnabled || enabled) {
            return;
        }
        if (departments.hasActiveReferences(id)) {
            throw ApiErrors.conflict("请先处理启用的下级部门、在职员工和部门范围内的角色授权");
        }
    }

    private Department toDepartment(long id, DepartmentInput input, boolean enabled, int defaultSortOrder) {
        int sortOrder = input.sortOrder() == null ? defaultSortOrder : input.sortOrder();
        return new Department(id, input.parentId(), input.code().trim(), input.name().trim(),
                input.description(), enabled, sortOrder);
    }
}
