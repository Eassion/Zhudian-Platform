package com.crm.organization.service;

import com.crm.auth.AuthSessions;
import com.crm.common.exception.ApiErrors;
import com.crm.common.security.PasswordPolicy;
import com.crm.organization.repository.RoleRepository;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;
import java.util.stream.Collectors;

@Service
public class AdministratorService {
    private final JdbcClient jdbc;
    private final OrganizationWrites writes;
    private final PermissionGroupService groups;
    private final EmployeeService employees;
    private final AuthSessions sessions;
    private final PasswordEncoder passwords;

    AdministratorService(JdbcClient jdbc, OrganizationWrites writes, PermissionGroupService groups,
                         EmployeeService employees, AuthSessions sessions, PasswordEncoder passwords) {
        this.jdbc=jdbc;
        this.writes=writes;
        this.groups=groups;
        this.employees=employees;
        this.sessions=sessions;
        this.passwords=passwords;
    }

    public record Member(long employeeId,String name,boolean active,boolean bootstrap) {}
    public record Roster(long id,long version,List<Member> members) {}

    @Transactional(readOnly=true)
    public Roster get(String login,long id) {
        groups.authorize(login);
        return roster(id);
    }

    private Roster roster(long id) {
        long version=jdbc.sql("""
                SELECT version FROM iam_permission_group WHERE id=? AND system_key='SUPER_ADMIN' AND enabled
                """).param(id).query(Long.class).optional().orElseThrow(() -> ApiErrors.notFound("管理组不存在"));
        var members=jdbc.sql("SELECT e.id AS employee_id,e.name,("+RoleRepository.ACTIVE+"""
                ) AS active,e.identity_kind='BOOTSTRAP' AS bootstrap
                FROM iam_group_member m JOIN org_employee e ON e.id=m.employee_id
                LEFT JOIN iam_account a ON a.id=e.account_id WHERE m.group_id=? ORDER BY e.id
                """).param(id).query(Member.class).list();
        return new Roster(id,version,members);
    }

    public Roster replace(String login,long id,String tag,Set<Long> requested) {
        return writes.runIdentityChange(() -> {
            long actor=groups.authorize(login);
            var old=roster(id);
            if (tag==null) throw new ResponseStatusException(HttpStatus.PRECONDITION_REQUIRED,"缺少 If-Match");
            if (!groups.etag(id,old.version()).equals(tag))
                throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED,"管理员名单已变化");
            var previous=old.members.stream().map(Member::employeeId).collect(Collectors.toSet());
            if (requested.equals(previous)) return old;
            for (long employee:requested) {
                if (previous.contains(employee)) continue;
                int added=jdbc.sql("""
                        INSERT INTO iam_group_member(group_id,employee_id)
                        SELECT ?,e.id FROM org_employee e JOIN iam_account a ON a.id=e.account_id
                        WHERE e.id=? AND e.identity_kind='PERSON' AND
                        """+RoleRepository.ACTIVE).params(id,employee).update();
                if (added!=1) throw ApiErrors.conflict("新管理员必须是在职且账号已激活的真实员工");
            }
            for (var member:old.members) {
                if (requested.contains(member.employeeId)) continue;
                if (member.bootstrap) {
                    jdbc.sql("""
                            UPDATE iam_account a JOIN org_employee e ON a.id=e.account_id
                            SET a.status='DISABLED' WHERE e.id=?
                            """).param(member.employeeId).update();
                } else {
                    employees.requireOrdinaryMembership(member.employeeId);
                }
                jdbc.sql("DELETE FROM iam_group_member WHERE group_id=? AND employee_id=?")
                        .params(id,member.employeeId).update();
                sessions.revokeEmployee(member.employeeId);
            }
            jdbc.sql("UPDATE iam_permission_group SET version=version+1,updated_by=? WHERE id=?").params(actor,id).update();
            var result=roster(id);
            if (result.members.stream().noneMatch(Member::active)) throw ApiErrors.conflict("至少保留一名可登录的管理员");
            return result;
        });
    }

    public void changePassword(String login,String current,String next) {
        writes.runIdentityChange(() -> {
            long actor=groups.authorize(login);
            if (!PasswordPolicy.isValid(next) || next.equals(current)) throw ApiErrors.badRequest("新密码不符合要求");
            String hash=jdbc.sql("""
                    SELECT a.password_hash FROM iam_account a JOIN org_employee e ON e.account_id=a.id
                    WHERE e.id=? FOR UPDATE
                    """).param(actor).query(String.class).single();
            if (!passwords.matches(current,hash)) throw ApiErrors.forbidden("原密码错误");
            jdbc.sql("""
                    UPDATE iam_account a JOIN org_employee e ON e.account_id=a.id SET a.password_hash=? WHERE e.id=?
                    """).params(passwords.encode(next),actor).update();
            sessions.revokeEmployee(actor);
            return null;
        });
    }
}
