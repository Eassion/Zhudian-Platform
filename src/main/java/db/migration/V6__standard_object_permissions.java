package db.migration;

import org.flywaydb.core.api.FlywayException;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.zip.CRC32;

public class V6__standard_object_permissions extends BaseJavaMigration {
    private static final ClassPathResource SCRIPT = new ClassPathResource("db/standard_object_permissions.sql");

    @Override
    public Integer getChecksum() {
        var crc = new CRC32();
        try {
            crc.update(SCRIPT.getContentAsByteArray());
            return (int) crc.getValue();
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    @Override
    public void migrate(Context context) throws Exception {
        // MySQL DDL 会隐式提交，必须在第一条 DDL 前完成存量检查。
        var connection = context.getConnection();
        try (var statement = connection.createStatement();
             var rows = statement.executeQuery("""
                    SELECT CONCAT('role ',m.group_id,'/',m.role_id) AS conflict FROM iam_group_member m
                    LEFT JOIN iam_role r ON r.id=m.role_id
                    WHERE m.role_id IS NOT NULL AND (r.id IS NULL OR r.is_builtin
                        OR r.role_type <> 1 OR (r.role_type IS NULL AND (r.business_name IS NOT NULL
                            OR EXISTS (SELECT 1 FROM crm_project_member p WHERE p.business_roles_bm_id=r.id))))
                    UNION ALL
                    SELECT CONCAT('action ',group_id,'/',object_code,'/',action_code)
                    FROM iam_group_action GROUP BY group_id,object_code,action_code
                    HAVING COUNT(DISTINCT scope_type)>1 OR (object_code,action_code) NOT IN (
                        ('expContract3X','VIEW'),('expContract3X','EDIT'),('paymentApp3X','VIEW'))
                    ORDER BY conflict
                    """)) {
            var conflicts = new ArrayList<String>();
            while (rows.next()) conflicts.add(rows.getString(1));
            if (!conflicts.isEmpty()) throw new FlywayException("请先核对权限组的角色或操作引用 " + conflicts);
        }
        ScriptUtils.executeSqlScript(connection, SCRIPT);
    }
}
