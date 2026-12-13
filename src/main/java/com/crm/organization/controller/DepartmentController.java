package com.crm.organization.controller;

import com.crm.organization.dto.DepartmentInput;
import com.crm.organization.model.Department;
import com.crm.organization.service.DepartmentService;
import com.crm.organization.vo.DepartmentNode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.security.Principal;
import java.util.List;

@RestController
@RequestMapping("/api/org")
class DepartmentController {
    private final DepartmentService departments;

    DepartmentController(DepartmentService departments) {
        this.departments = departments;
    }

    // 查询可见的部门树，可指定是否包含已停用部门。
    @GetMapping("/departments/tree")
    List<DepartmentNode> tree(Principal actor, @RequestParam(defaultValue = "false") boolean includeDisabled) {
        return departments.tree(actor.getName(), includeDisabled);
    }

    // 根据部门 ID 查询部门详情。
    @GetMapping("/departments/{id}")
    Department department(Principal actor, @PathVariable @Positive long id) {
        return departments.get(actor.getName(), id);
    }

    // 新增一个顶层部门或指定上级下的子部门。
    @PostMapping("/departments")
    ResponseEntity<Department> addDepartment(Principal actor, @Valid @RequestBody DepartmentInput input) {
        Department created = departments.create(actor.getName(), input);
        return ResponseEntity.created(URI.create("/api/org/departments/" + created.id())).body(created);
    }

    // 更新指定部门的资料、上级、排序和启用状态。
    @PutMapping("/departments/{id}")
    Department updateDepartment(Principal actor, @PathVariable @Positive long id,
                                @Valid @RequestBody DepartmentInput input) {
        return departments.update(actor.getName(), id, input);
    }

    // 删除没有子部门、任职和授权关联的部门。
    @DeleteMapping("/departments/{id}")
    ResponseEntity<Void> deleteDepartment(Principal actor, @PathVariable @Positive long id) {
        departments.delete(actor.getName(), id);
        return ResponseEntity.noContent().build();
    }
}
