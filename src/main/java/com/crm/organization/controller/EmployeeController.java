package com.crm.organization.controller;

import com.crm.common.web.Page;
import com.crm.organization.model.EmployeeModels.Account;
import com.crm.organization.model.EmployeeModels.FeishuAccount;
import com.crm.organization.service.ActivationService;
import com.crm.organization.service.EmployeeAccounts;
import com.crm.organization.service.EmployeeCommands;
import com.crm.organization.service.EmployeeQueries;
import com.crm.organization.service.EmployeeService;
import com.crm.organization.vo.EmployeeDetail;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.security.Principal;
import java.util.Map;

import static com.crm.organization.dto.EmployeeRequests.*;

@RestController
@RequestMapping("/api/org")
class EmployeeController {
    private final EmployeeService employees;
    private final EmployeeQueries queries;
    private final EmployeeCommands commands;
    private final EmployeeAccounts accounts;
    private final ActivationService invitations;

    EmployeeController(EmployeeService employees, EmployeeQueries queries, EmployeeCommands commands,
                       EmployeeAccounts accounts, ActivationService invitations) {
        this.employees = employees;
        this.queries = queries;
        this.commands = commands;
        this.accounts = accounts;
        this.invitations = invitations;
    }

    @GetMapping("/employees")
    Page<Map<String, Object>> employeeList(Principal actor, @Valid @ModelAttribute Search query) {
        return queries.search(actor.getName(), query);
    }

    @GetMapping("/employees/activation-summary")
    EmployeeQueries.Summary summary(Principal actor) {
        return queries.summary(actor.getName());
    }

    @PostMapping("/employees/{id}/activation-invitations")
    ResponseEntity<ActivationService.Result> invite(Principal actor, @PathVariable @Positive long id,
                                                     @Valid @RequestBody Invitation input) {
        var result = invitations.invite(actor.getName(), id, input.channel());
        return ResponseEntity.status(result.sent() ? 200 : 202).body(result);
    }

    @PutMapping("/employees/batch/roles")
    EmployeeCommands.Result roles(Principal actor, @Valid @RequestBody BatchRoles input) {
        return commands.roles(actor.getName(), input);
    }

    @PutMapping("/employees/batch/manager")
    EmployeeCommands.Result manager(Principal actor, @Valid @RequestBody BatchManager input) {
        return commands.manager(actor.getName(), input);
    }

    @PutMapping("/employees/batch/departments")
    EmployeeCommands.Result departments(Principal actor, @Valid @RequestBody BatchDepartments input) {
        return commands.departments(actor.getName(), input);
    }

    @PutMapping("/employees/batch/account-status")
    EmployeeCommands.Result status(Principal actor, @Valid @RequestBody BatchStatus input) {
        return commands.status(actor.getName(), input);
    }

    @PostMapping("/employees/batch/resign")
    EmployeeCommands.Result resign(Principal actor, @Valid @RequestBody Resign input) {
        return commands.resign(actor.getName(), input);
    }

    // 查询指定员工的个人资料和任职部门。
    @GetMapping("/employees/{id}")
    EmployeeDetail employee(Principal actor, @PathVariable @Positive long id) {
        return queries.get(actor.getName(), id);
    }

    // 创建员工档案，并按请求设置主部门和兼职部门。
    @PostMapping("/employees")
    ResponseEntity<EmployeeDetail> addEmployee(Principal actor, @Valid @RequestBody EmployeeInput input) {
        EmployeeDetail created = commands.save(actor.getName(), null, input);
        return ResponseEntity.created(URI.create("/api/org/employees/" + created.employee().fields().id()))
                .cacheControl(CacheControl.noStore())
                .body(created);
    }

    // 更新指定员工的资料、直属上级和在职状态。
    @PutMapping("/employees/{id}")
    EmployeeDetail updateEmployee(Principal actor, @PathVariable @Positive long id,
                                  @Valid @RequestBody EmployeeInput input) {
        return commands.save(actor.getName(), id, input);
    }

    // 替换指定员工的主部门和兼职部门，用于调岗。
    @PutMapping("/employees/{id}/departments")
    EmployeeDetail employeeDepartments(Principal actor, @PathVariable @Positive long id,
                                       @Valid @RequestBody EmployeeDepartments input) {
        return commands.replaceDepartments(actor.getName(), id, input);
    }

    // 查询指定员工的登录名和账号状态。
    @GetMapping("/employees/{id}/account")
    Account account(Principal actor, @PathVariable @Positive long id) {
        return accounts.getAccount(actor.getName(), id);
    }

    // 给指定员工开通账号，或修改已有账号的登录信息和状态。
    @PutMapping("/employees/{id}/account")
    Account configureAccount(Principal actor, @PathVariable @Positive long id, @Valid @RequestBody AccountInput input) {
        return accounts.configureAccount(actor.getName(), id, input);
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
