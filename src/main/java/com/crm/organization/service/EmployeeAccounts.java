package com.crm.organization.service;

import com.crm.auth.AuthSessions;
import com.crm.auth.LoginPhone;
import com.crm.common.exception.ApiErrors;
import com.crm.common.security.PasswordPolicy;
import com.crm.organization.repository.AccountRepository;
import com.crm.organization.repository.RoleRepository;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.Objects;
import java.util.Set;

import static com.crm.organization.dto.EmployeeRequests.*;
import static com.crm.organization.model.EmployeeModels.*;
import static com.crm.organization.service.OrganizationAccess.*;

@Service
public class EmployeeAccounts {
    private final JdbcClient jdbc;
    private final OrganizationAccess access;
    private final OrganizationWrites writes;
    private final AccountRepository accounts;
    private final RoleRepository roles;
    private final EmployeeService employees;
    private final PasswordEncoder passwords;
    private final AuthSessions sessions;

    EmployeeAccounts(JdbcClient jdbc, OrganizationAccess access, OrganizationWrites writes, AccountRepository accounts,
                     RoleRepository roles, EmployeeService employees, PasswordEncoder passwords, AuthSessions sessions) {
        this.jdbc = jdbc;
        this.access = access;
        this.writes = writes;
        this.accounts = accounts;
        this.roles = roles;
        this.employees = employees;
        this.passwords = passwords;
        this.sessions = sessions;
    }

    @Transactional(readOnly = true)
    public Account getAccount(String login, long id) {
        access.requireCompany(access.employeeId(login), ACCOUNT_READ);
        employees.requireEmployee(id);
        return accounts.findForEmployee(id).orElseThrow(() -> ApiErrors.notFound("员工尚未开通账号"));
    }

    public Account configureAccount(String login, long id, AccountInput input) {
        return writes.runIdentityChange(() -> {
            long actor = access.employeeId(login);
            access.requireCompany(actor, ACCOUNT_MANAGE);
            employees.checkAdministratorEdit(actor, id);
            employees.requireEmployee(id);
            save(actor, id, new Provision(input.loginName(), input.password(), input.status(),
                    input.loginMethod()));
            return accounts.findForEmployee(id).orElseThrow();
        });
    }

    record Contact(String employeeNo, String phone, String email) {}
    record State(long id, String loginName, LoginMethod loginMethod, AccountStatus status, boolean activated) {}

    Contact contact(long id) {
        return jdbc.sql("SELECT employee_no,phone,email FROM org_employee WHERE id=?")
                .param(id).query(Contact.class).single();
    }

    private State state(long id) {
        return jdbc.sql("""
                SELECT a.id,a.login_name,a.login_method,a.status,a.activated FROM iam_account a
                JOIN org_employee e ON a.id=e.account_id WHERE e.id=? FOR UPDATE
                """).param(id).query(State.class).optional().orElse(null);
    }

    private String loginPhone(Contact contact, LoginMethod method) {
        if (method == LoginMethod.EMAIL && contact.email == null) throw ApiErrors.badRequest("邮箱登录需要提供邮箱");
        if (method != LoginMethod.PHONE) return null;
        String normalized = LoginPhone.normalize(contact.phone);
        if (normalized == null) throw ApiErrors.badRequest("请提供有效的登录手机号");
        return normalized;
    }

    void contactsChanged(long actor, long id, Contact previous, boolean configuring) {
        Contact current = contact(id);
        boolean phone = !Objects.equals(current.phone, previous.phone);
        boolean email = !Objects.equals(current.email, previous.email);
        if (!phone && !email) return;
        State account = state(id);
        if (account == null) return;
        if (email || account.loginMethod == LoginMethod.PHONE || !account.activated) {
            access.requireCompany(actor, ACCOUNT_MANAGE);
            access.requireDelegable(actor, roles.findAssignedPermissions(id));
            sessions.revokeAccount(account.id);
        }
        if (!configuring) {
            jdbc.sql("UPDATE iam_account SET login_phone=? WHERE id=?")
                    .params(loginPhone(current, account.loginMethod), account.id).update();
        }
    }

    private String defaultPassword() {
        return jdbc.sql("""
                SELECT JSON_UNQUOTE(config_value) FROM sys_config
                WHERE config_key='security.default_password' AND config_type='SYSTEM'
                  AND NOT visible AND JSON_TYPE(config_value)='STRING'
                """).query(String.class).optional().filter(PasswordPolicy::isValid)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                        "新员工默认密码未配置或不符合密码规则"));
    }

    void save(long actor, long id, Provision input) {
        access.requireDelegable(actor, roles.findAssignedPermissions(id));
        State old = state(id);
        Contact contact = contact(id);
        LoginMethod method = input.loginMethod() != null ? input.loginMethod()
                : old == null ? LoginMethod.ACCOUNT : old.loginMethod;
        String phone = loginPhone(contact, method);
        String name = input.loginName() != null ? input.loginName().strip()
                : old == null ? contact.employeeNo : old.loginName;
        if (name.isBlank()) throw ApiErrors.badRequest("登录名不能为空");
        String password = input.password();
        if (old == null) {
            if (password != null) throw ApiErrors.badRequest("开户时不能指定初始密码");
            password = defaultPassword();
        } else if (password != null) {
            if (!old.activated) throw ApiErrors.conflict("待激活账号须由本人激活");
            if (!PasswordPolicy.isValid(password)) throw ApiErrors.badRequest(PasswordPolicy.REQUIREMENTS);
        }
        AccountStatus status = input.status() != null ? input.status()
                : old != null ? old.status : AccountStatus.PENDING;
        if (old != null && !old.activated && status == AccountStatus.ACTIVE) {
            throw ApiErrors.conflict("尚未激活，不能直接启用");
        }
        if (old == null || password != null || (status == AccountStatus.ACTIVE && old.status != status)) {
            access.guardEmployeeGroups(actor, Set.of(id), false);
        }
        String hash = password == null ? null : passwords.encode(password);
        long accountId;
        if (old == null) {
            accountId = accounts.insert(name, hash, status == AccountStatus.ACTIVE ? AccountStatus.PENDING : status);
            accounts.linkToEmployee(accountId, id, actor);
        } else {
            accountId = old.id;
            if (status != AccountStatus.ACTIVE) access.protectLastAdministrator(id);
            accounts.update(accountId, name, hash, status);
            if (hash != null || old.status != status || !old.loginName.equals(name) || method != old.loginMethod) {
                sessions.revokeAccount(accountId);
            }
        }
        jdbc.sql("UPDATE iam_account SET login_method=?,login_phone=? WHERE id=?")
                .params(method.name(), phone, accountId).update();
        if (old == null || status != old.status) recordFreeze(accountId, status, null);
    }

    Runnable planStatus(long actor, long id, AccountStatus requested, String reason) {
        State old = state(id);
        if (old == null) throw ApiErrors.conflict("该员工尚未开通登录账号");
        AccountStatus target = requested == AccountStatus.ACTIVE && !old.activated ? AccountStatus.PENDING : requested;
        if (old.status == target) return null;
        if (requested == AccountStatus.ACTIVE) {
            access.requireDelegable(actor, roles.findAssignedPermissions(id));
            access.guardEmployeeGroups(actor, Set.of(id), false);
        }
        return () -> {
            if (target == AccountStatus.FROZEN) access.protectLastAdministrator(id);
            accounts.update(old.id, old.loginName, null, target);
            recordFreeze(old.id, target, reason);
            sessions.revokeAccount(old.id);
        };
    }

    private void recordFreeze(long id, AccountStatus status, String reason) {
        boolean frozen = status == AccountStatus.FROZEN;
        jdbc.sql("UPDATE iam_account SET frozen_at=IF(?,UTC_TIMESTAMP(6),NULL),frozen_reason=? WHERE id=?")
                .params(frozen, frozen ? reason : null, id).update();
    }
}
