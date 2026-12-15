package com.crm.organization.controller;

import com.crm.organization.dto.DepartmentInput;
import com.crm.organization.dto.DepartmentRequests.*;
import com.crm.organization.model.Department;
import com.crm.organization.service.DepartmentActions;
import com.crm.organization.service.DepartmentService;
import com.crm.organization.vo.DepartmentDetail;
import com.crm.organization.vo.DepartmentDetail.Candidate;
import com.crm.organization.vo.DepartmentDetail.Person;
import com.crm.organization.vo.DepartmentImpact;
import com.crm.organization.vo.DepartmentNode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.security.Principal;
import java.util.List;

@RestController
@RequestMapping("/api/org/departments")
class DepartmentController {
    private final DepartmentService departments;
    private final DepartmentActions actions;

    DepartmentController(DepartmentService departments, DepartmentActions actions) {
        this.departments = departments;
        this.actions = actions;
    }

    @GetMapping("/tree")
    List<DepartmentNode> tree(Principal actor, @RequestParam(defaultValue = "false") boolean includeDisabled) {
        return departments.tree(actor.getName(), includeDisabled);
    }

    @GetMapping
    List<Department> list(Principal actor, @RequestParam(required = false) @Positive Long departmentId,
                          @RequestParam(defaultValue = "true") boolean includeChildren,
                          @RequestParam(required = false) Boolean enabled,
                          @RequestParam(defaultValue = "") @Size(max = 128) String keyword) {
        return departments.list(actor.getName(), departmentId, includeChildren, enabled, keyword);
    }

    @GetMapping("/{id}")
    DepartmentDetail department(Principal actor, @PathVariable @Positive long id) {
        return departments.get(actor.getName(), id);
    }

    @PostMapping
    ResponseEntity<Department> addDepartment(Principal actor, @Valid @RequestBody DepartmentInput input) {
        Department created = departments.create(actor.getName(), input);
        return ResponseEntity.created(URI.create("/api/org/departments/" + created.id())).body(created);
    }

    @PutMapping("/{id}")
    Department updateDepartment(Principal actor, @PathVariable @Positive long id,
                                @Valid @RequestBody DepartmentInput input) {
        return departments.update(actor.getName(), id, input);
    }

    @PutMapping("/order")
    ResponseEntity<Void> sort(Principal actor, @Valid @RequestBody Order order) {
        departments.sort(actor.getName(), order);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{id}/managers")
    List<Person> managers(Principal actor, @PathVariable @Positive long id) {
        return departments.get(actor.getName(), id).managers();
    }

    @GetMapping("/{id}/manager-candidates")
    List<Candidate> candidates(Principal actor, @PathVariable @Positive long id,
                               @RequestParam(defaultValue = "") @Size(max = 128) String keyword) {
        return departments.candidates(actor.getName(), id, keyword);
    }

    @PutMapping("/{id}/managers")
    List<Person> managers(Principal actor, @PathVariable @Positive long id, @Valid @RequestBody Managers input) {
        return departments.setManagers(actor.getName(), id, input.employeeIds());
    }

    @PostMapping("/{id}/preview")
    DepartmentImpact preview(Principal actor, @PathVariable @Positive long id, @Valid @RequestBody Preview input) {
        return actions.preview(actor.getName(), id, input.operation(), input.targetId());
    }

    @PostMapping("/{id}/merge")
    long merge(Principal actor, @PathVariable @Positive long id, @Valid @RequestBody Confirm input) {
        return actions.execute(actor.getName(), id, Operation.MERGE, input.targetId(), input.confirmation());
    }

    @PostMapping("/{id}/disable")
    long disable(Principal actor, @PathVariable @Positive long id, @Valid @RequestBody Confirm input) {
        return actions.execute(actor.getName(), id, Operation.DISABLE, input.targetId(), input.confirmation());
    }

    @PostMapping("/{id}/copy")
    ResponseEntity<Long> copy(Principal actor, @PathVariable @Positive long id, @Valid @RequestBody Confirm input) {
        long created = actions.execute(actor.getName(), id, Operation.COPY, input.targetId(), input.confirmation());
        return ResponseEntity.created(URI.create("/api/org/departments/" + created)).body(created);
    }

    @DeleteMapping("/{id}")
    ResponseEntity<Void> deleteDepartment(Principal actor, @PathVariable @Positive long id,
            @RequestHeader(value = "X-Department-Confirmation", required = false) String confirmation) {
        actions.execute(actor.getName(), id, Operation.DELETE, null, confirmation);
        return ResponseEntity.noContent().build();
    }
}
