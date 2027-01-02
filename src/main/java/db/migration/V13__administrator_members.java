package db.migration;

import org.flywaydb.core.api.FlywayException;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.slf4j.LoggerFactory;

import java.sql.Statement;
import java.sql.SQLException;
import java.util.*;

public class V13__administrator_members extends BaseJavaMigration {
    private static final String OLD = """
            SELECT g.employee_id FROM iam_employee_role g JOIN iam_role r ON r.id=g.role_id
            WHERE r.is_builtin AND r.enabled AND r.code='ORG_ADMIN'
              AND g.scope_type='COMPANY' AND g.department_id IS NULL
            """;
    private static final String NEW = """
            SELECT m.employee_id FROM iam_group_member m JOIN iam_permission_group g ON g.id=m.group_id
            WHERE g.system_key='SUPER_ADMIN' AND g.enabled
            """;

    private Map<Long,Boolean> members(Statement s,String source) throws SQLException {
        var result = new TreeMap<Long,Boolean>();
        try (var rows=s.executeQuery("""
                SELECT t.employee_id,e.employment_status='ACTIVE' AND a.status='ACTIVE'
                    AND a.activated AND NULLIF(a.password_hash,'') IS NOT NULL
                FROM (
                """+source+") t JOIN org_employee e ON e.id=t.employee_id LEFT JOIN iam_account a ON a.id=e.account_id")) {
            while (rows.next()) result.put(rows.getLong(1),rows.getBoolean(2));
        }
        return result;
    }

    @Override
    public void migrate(Context context) throws Exception {
        try (var s=context.getConnection().createStatement()) {
            var old = members(s,OLD);
            try (var rs=s.executeQuery("""
                    SELECT (SELECT COUNT(*) FROM iam_permission_group WHERE system_key='SUPER_ADMIN' AND enabled),
                       (SELECT COUNT(*) FROM iam_group_member m JOIN iam_permission_group g ON m.group_id=g.id
                         WHERE g.system_key='SUPER_ADMIN'),
                       EXISTS(SELECT 1 FROM org_employee) OR EXISTS(SELECT 1 FROM iam_account),
                       (SELECT COUNT(*) FROM iam_employee_role g JOIN iam_role r ON r.id=g.role_id
                         WHERE r.is_builtin AND r.code='ORG_ADMIN')
                    """)) {
                rs.next();
                if (rs.getInt(1)!=1 || rs.getInt(2)!=0 || rs.getInt(4)!=old.size()
                        || rs.getBoolean(3) && !old.containsValue(true))
                    throw new FlywayException("请先核对超级管理员组、内置角色和现有可登录管理员");
            }
            s.execute("""
                    ALTER TABLE org_employee ADD identity_kind VARCHAR(16) NOT NULL DEFAULT 'PERSON',
                        ADD CHECK (identity_kind IN ('PERSON','BOOTSTRAP'))
                    """);
            // 仅识别与旧初始化代码吻合、无人工授予、从未进入组织任职的占位记录。
            s.execute("""
                    UPDATE org_employee e JOIN iam_account a ON a.id=e.account_id
                    JOIN iam_employee_role g ON g.employee_id=e.id
                    JOIN iam_role r ON r.id=g.role_id AND r.is_builtin AND r.code='ORG_ADMIN'
                    SET e.identity_kind='BOOTSTRAP',e.updated_at=e.updated_at
                    WHERE e.employee_no='EMP00001' AND e.name='系统管理员' AND a.login_name='admin'
                      AND e.created_by IS NULL AND e.updated_by IS NULL AND g.granted_by IS NULL
                      AND e.phone IS NULL AND e.email IS NULL AND e.manager_id IS NULL
                      AND e.created_at BETWEEN a.created_at AND g.granted_at
                      AND TIMESTAMPDIFF(SECOND,a.created_at,g.granted_at) BETWEEN 0 AND 10
                      AND NOT EXISTS(SELECT 1 FROM org_employee_department d WHERE d.employee_id=e.id)
                    """);
            try (var r=s.executeQuery("""
                    SELECT id FROM org_employee WHERE employee_no='EMP00001' AND identity_kind='PERSON'
                    """)) {
                if (r.next()) LoggerFactory.getLogger(getClass()).warn("未确认初始化身份，保留员工可见，待复核 ID={}",r.getLong(1));
            }
            s.executeUpdate("""
                    INSERT INTO iam_group_member(group_id,employee_id)
                    SELECT g.id,t.employee_id FROM iam_permission_group g CROSS JOIN (
                    """+OLD+") t WHERE g.system_key='SUPER_ADMIN'");
            if (!old.equals(members(s,NEW))) throw new FlywayException("迁移前后管理员或可登录集合不一致");
            s.executeUpdate("""
                    DELETE g FROM iam_employee_role g JOIN iam_role r ON r.id=g.role_id
                    WHERE r.is_builtin AND r.code='ORG_ADMIN'
                    """);
            s.executeUpdate("UPDATE iam_role SET enabled=FALSE WHERE is_builtin AND code='ORG_ADMIN'");
            if (!old.isEmpty()) s.executeUpdate("UPDATE iam_permission_group SET version=version+1 WHERE system_key='SUPER_ADMIN'");
        }
    }
}
