package com.crm.organization.service;

import com.crm.common.exception.ApiErrors;
import com.crm.organization.model.RoleModels.ScopeType;
import com.crm.organization.repository.EmployeeRepository;
import com.crm.organization.vo.EmployeeDetail;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.security.SecureRandom;
import java.util.*;

import static com.crm.organization.dto.EmployeeRequests.*;
import static com.crm.organization.model.EmployeeModels.*;
import static com.crm.organization.service.OrganizationAccess.*;

@Service
public class EmployeeCommands {
    private static final SecureRandom RANDOM = new SecureRandom();

    private final OrganizationWrites writes;
    private final OrganizationAccess access;
    private final EmployeeService employees;
    private final EmployeeRepository repository;
    private final EmployeeQueries queries;
    private final RoleService roles;
    private final EmployeeAccounts accounts;
    private final ActivationService invitations;

    EmployeeCommands(OrganizationWrites writes, OrganizationAccess access, EmployeeService employees,
                     EmployeeRepository repository, EmployeeQueries queries, RoleService roles,
                     EmployeeAccounts accounts, ActivationService invitations) {
        this.writes = writes;
        this.access = access;
        this.employees = employees;
        this.repository = repository;
        this.queries = queries;
        this.roles = roles;
        this.accounts = accounts;
        this.invitations = invitations;
    }

    private record Saved(EmployeeDetail detail, ActivationService.Job job) {}

    public EmployeeDetail save(String login, Long id, EmployeeInput input) {
        Saved saved = writes.runIdentityChange(() -> {
            long actor = access.employeeId(login);
            access.requireCompany(actor, EMPLOYEE_MANAGE);
            Provision provision = input.account;
            if (provision != null) access.requireCompany(actor, ACCOUNT_MANAGE);
            if (input.roleGrants != null) access.requireCompany(actor, ROLE_ASSIGN);
            String initialPassword = null;
            if (Boolean.TRUE.equals(input.generateInitialPassword)) {
                if (id != null || provision == null || provision.password() != null
                        || Boolean.TRUE.equals(provision.sendInvitation())
                        || (provision.loginMethod() != LoginMethod.PHONE && provision.loginMethod() != LoginMethod.EMAIL)) {
                    throw ApiErrors.badRequest("仅为新建的手机或邮箱登录账号生成初始密码");
                }
                byte[] bytes = new byte[18];
                RANDOM.nextBytes(bytes);
                initialPassword = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
                provision = new Provision(provision.loginName(), initialPassword, AccountStatus.PENDING,
                        provision.loginMethod(), false, null);
            }
            if (id != null) employees.requireEmployee(id);
            var previous = id == null ? null : accounts.contact(id);
            long target = employees.saveProfile(actor, id, input);
            if (previous != null) accounts.contactsChanged(actor, target, previous, provision != null);
            LoginMethod method = provision == null ? null : accounts.save(actor, target, provision);
            if (input.roleGrants != null) {
                var change = roles.planGrants(actor, target, RoleMode.REPLACE, input.roleGrants);
                if (change != null) change.run();
            }
            ActivationService.Job job = null;
            if (provision != null && Boolean.TRUE.equals(provision.sendInvitation())) {
                Channel channel = provision.channel() != null ? provision.channel()
                        : method == LoginMethod.PHONE ? Channel.SMS : Channel.EMAIL;
                job = invitations.enqueue(target, channel);
            }
            EmployeeDetail detail = queries.afterWrite(actor, target);
            if (initialPassword != null) {
                var summaries = new LinkedHashMap<>(detail.summaries());
                summaries.put("initialPassword", initialPassword);
                detail = new EmployeeDetail(detail.employee(), detail.departments(), summaries);
            }
            return new Saved(detail, job);
        });
        if (saved.job != null) invitations.dispatch(saved.job.id());
        return saved.detail;
    }

    public EmployeeDetail replaceDepartments(String login, long id, EmployeeDepartments input) {
        return writes.runIdentityChange(() -> {
            long actor = access.employeeId(login);
            access.requireCompany(actor, EMPLOYEE_MANAGE);
            var employee = employees.requireEmployee(id);
            var change = employees.planDepartments(actor, id, employee.employmentStatus(), input,
                    employees.checkAdministratorEdit(actor, id));
            if (change != null) change.run();
            return queries.afterWrite(actor, id);
        });
    }

    public record Result(int total, int affected, int unchanged) {}
    private record Failure(long employeeId, String reason) {}
    private record Change(long id, Runnable apply) {}
    private interface Planner {
        Runnable plan(long actor, Employee employee, boolean administrator);
    }

    private Result batch(String login, String permission, Set<Long> ids, Planner planner) {
        return writes.runIdentityChange(() -> {
            long actor = access.employeeId(login);
            access.requireCompany(actor, permission);
            List<Failure> errors = new ArrayList<>();
            List<Change> changes = new ArrayList<>();
            for (long id : new TreeSet<>(ids)) {
                try {
                    boolean administrator = employees.checkAdministratorEdit(actor, id);
                    var change = planner.plan(actor, employees.requireEmployee(id), administrator);
                    if (change != null) changes.add(new Change(id, change));
                } catch (ResponseStatusException ex) {
                    if (ex.getStatusCode().value() != 409 && ex.getStatusCode().value() != 404) throw ex;
                    errors.add(new Failure(id, ex.getReason()));
                }
            }
            if (!errors.isEmpty()) throw conflict(errors);
            for (var change : changes) {
                try {
                    change.apply.run();
                } catch (ResponseStatusException ex) {
                    if (ex.getStatusCode().value() != 409) throw ex;
                    throw conflict(List.of(new Failure(change.id, ex.getReason())));
                }
            }
            return new Result(ids.size(), changes.size(), ids.size() - changes.size());
        });
    }

    private ResponseStatusException conflict(List<Failure> errors) {
        var ex = ApiErrors.conflict("存在不满足操作条件的员工，本次未执行任何修改");
        ex.getBody().setProperty("code", "EMPLOYEE_BATCH_CONFLICT");
        ex.getBody().setProperty("errors", errors);
        return ex;
    }

    public Result roles(String login, BatchRoles input) {
        RoleMode mode = input.mode() == null ? RoleMode.ADD : input.mode();
        if (mode != RoleMode.REPLACE && input.roleGrants().isEmpty()) throw ApiErrors.badRequest("请指定角色授权");
        for (var key : input.roleGrants()) {
            if ((key.scopeType() == ScopeType.COMPANY) != (key.departmentId() == null)) {
                throw ApiErrors.badRequest("授权范围与部门不匹配");
            }
        }
        return batch(login, ROLE_ASSIGN, input.employeeIds(), (actor, employee, admin) ->
                roles.planGrants(actor, employee.id(), mode, input.roleGrants()));
    }

    public Result manager(String login, BatchManager input) {
        return batch(login, EMPLOYEE_MANAGE, input.employeeIds(), (actor, employee, admin) -> {
            if (input.managerId() != null && input.employeeIds().contains(input.managerId())) {
                throw ApiErrors.conflict("直属上级不能是本批员工");
            }
            // 整批指向同一上级，若上级汇报链经过任意目标，该目标的检查必定发现循环。
            employees.validateManager(employee.id(), input.managerId());
            return Objects.equals(employee.managerId(), input.managerId()) ? null
                    : () -> employees.changeManager(actor, employee.id(), input.managerId());
        });
    }

    public Result status(String login, BatchStatus input) {
        if (input.status() != AccountStatus.ACTIVE && input.status() != AccountStatus.FROZEN) {
            throw ApiErrors.badRequest("仅支持启用或冻结");
        }
        return batch(login, ACCOUNT_MANAGE, input.employeeIds(), (actor, employee, admin) ->
                accounts.planStatus(actor, employee.id(), input.status(), input.reason()));
    }

    public Result resign(String login, Resign input) {
        return batch(login, EMPLOYEE_MANAGE, input.employeeIds(), (actor, employee, admin) ->
                employee.employmentStatus() == EmploymentStatus.LEFT ? null
                        : () -> employees.resign(actor, employee.id(), input.reason()));
    }

    public Result departments(String login, BatchDepartments input) {
        boolean primary = input.hasPrimary();
        boolean additional = input.additionalDepartmentIds != null;
        boolean valid = switch (input.mode) {
            case CHANGE_PRIMARY -> primary && input.primaryDepartmentId() != null && !additional;
            case ADD_ADDITIONAL, REMOVE_ADDITIONAL -> !primary && additional && !input.additionalDepartmentIds.isEmpty();
            case REPLACE -> primary && additional;
        };
        if (!valid) throw ApiErrors.badRequest("部门调整模式与提交字段不匹配");
        return batch(login, EMPLOYEE_MANAGE, input.employeeIds, (actor, employee, admin) -> {
            Long main = null;
            Set<Long> others = new LinkedHashSet<>();
            for (var membership : repository.findMemberships(employee.id())) {
                if (membership.primary()) main = membership.departmentId();
                else others.add(membership.departmentId());
            }
            switch (input.mode) {
                case CHANGE_PRIMARY -> {
                    main = input.primaryDepartmentId();
                    others.remove(main);
                }
                case ADD_ADDITIONAL -> others.addAll(input.additionalDepartmentIds);
                case REMOVE_ADDITIONAL -> {
                    if (main != null && input.additionalDepartmentIds.contains(main)) {
                        throw ApiErrors.conflict("移除兼职不能删除主部门");
                    }
                    others.removeAll(input.additionalDepartmentIds);
                }
                case REPLACE -> {
                    main = input.primaryDepartmentId();
                    others = input.additionalDepartmentIds;
                }
            }
            if (main != null && others.contains(main)) throw ApiErrors.conflict("主部门不能重复出现在兼职部门中");
            return employees.planDepartments(actor, employee.id(), employee.employmentStatus(),
                    new EmployeeDepartments(main, others), admin);
        });
    }
}
