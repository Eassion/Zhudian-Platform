package com.crm.organization.controller;

import com.crm.common.web.Page;
import com.crm.organization.model.EmployeeModels.Account;
import com.crm.organization.model.EmployeeModels.Employee;
import com.crm.organization.model.EmployeeModels.EmploymentStatus;
import com.crm.organization.model.EmployeeModels.FeishuAccount;
import com.crm.organization.service.EmployeeService;
import com.crm.organization.vo.EmployeeDetail;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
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

import static com.crm.organization.dto.EmployeeRequests.*;

@RestController
@RequestMapping("/api/org")
class EmployeeController {
    private final EmployeeService employees;

    EmployeeController(EmployeeService employees) {
        this.employees = employees;
    }

    // 按关键字、部门和在职状态分页查询员工。
    @GetMapping("/employees")
    Page<Employee> employeeList(Principal actor, @RequestParam(required = false) @Size(max = 128) String keyword,
                                @RequestParam(required = false) @Positive Long departmentId,
                                @RequestParam(required = false) EmploymentStatus status,
                                @RequestParam(defaultValue = "0") @Min(0) int page,
                                @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return employees.search(actor.getName(), keyword, departmentId, status, page, size);
    }

    // 查询指定员工的个人资料和任职部门。
    @GetMapping("/employees/{id}")
    EmployeeDetail employee(Principal actor, @PathVariable @Positive long id) {
        return employees.get(actor.getName(), id);
    }

    // 创建员工档案，并按请求设置主部门和兼职部门。
    @PostMapping("/employees")
    ResponseEntity<EmployeeDetail> addEmployee(Principal actor, @Valid @RequestBody EmployeeCreate input) {
        EmployeeDetail created = employees.create(actor.getName(), input);
        return ResponseEntity.created(URI.create("/api/org/employees/" + created.employee().id())).body(created);
    }

    // 更新指定员工的资料、直属上级和在职状态。
    @PutMapping("/employees/{id}")
    EmployeeDetail updateEmployee(Principal actor, @PathVariable @Positive long id,
                                  @Valid @RequestBody EmployeeInput input) {
        return employees.update(actor.getName(), id, input);
    }

    // 替换指定员工的主部门和兼职部门，用于调岗。
    @PutMapping("/employees/{id}/departments")
    EmployeeDetail employeeDepartments(Principal actor, @PathVariable @Positive long id,
                                       @Valid @RequestBody EmployeeDepartments input) {
        return employees.replaceDepartments(actor.getName(), id, input);
    }

    // 查询指定员工的登录名和账号状态。
    @GetMapping("/employees/{id}/account")
    Account account(Principal actor, @PathVariable @Positive long id) {
        return employees.getAccount(actor.getName(), id);
    }

    // 给指定员工开通账号，或修改已有账号的登录信息和状态。
    @PutMapping("/employees/{id}/account")
    Account configureAccount(Principal actor, @PathVariable @Positive long id, @Valid @RequestBody AccountInput input) {
        return employees.configureAccount(actor.getName(), id, input);
    }

    @GetMapping("/employees/{id}/feishu-account")
    FeishuAccount feishuAccount(Principal actor, @PathVariable @Positive long id) {
        return employees.getFeishuAccount(actor.getName(), id);
    }

    @PutMapping("/employees/{id}/feishu-account")
    FeishuAccount bindFeishuAccount(Principal actor, @PathVariable @Positive long id,
                                    @Valid @RequestBody FeishuAccountInput input) {
        return employees.bindFeishuAccount(actor.getName(), id, input);
    }

    @DeleteMapping("/employees/{id}/feishu-account")
    ResponseEntity<Void> unbindFeishuAccount(Principal actor, @PathVariable @Positive long id) {
        employees.unbindFeishuAccount(actor.getName(), id);
        return ResponseEntity.noContent().build();
    }
}
