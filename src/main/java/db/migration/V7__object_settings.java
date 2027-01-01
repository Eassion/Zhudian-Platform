package db.migration;

import org.flywaydb.core.api.FlywayException;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

public class V7__object_settings extends BaseJavaMigration {
    @Override
    public void migrate(Context context) throws Exception {
        try (var s = context.getConnection().createStatement()) {
            try (var r = s.executeQuery("""
                    SELECT CONCAT('group ',id) FROM iam_permission_group
                    WHERE name IN ('企业负责人','企业管理员','员工','部门负责人','部门管理员','超级管理员')
                       OR code IN ('ent_manager','ent_admin','employee','dept_manager','dept_admin','administrator')
                    UNION ALL SELECT 'catalog' WHERE (SELECT COUNT(*) FROM sys_object WHERE parent_code IS NULL)<>101
                      OR (SELECT COUNT(parent_code) FROM sys_object)<>69
                      OR (SELECT COUNT(*) FROM sys_object_action)<>3
                      OR EXISTS (SELECT 1 FROM sys_object_action WHERE (object_code,action_code) NOT IN
                        (('expContract3X','VIEW'),('expContract3X','EDIT'),('paymentApp3X','VIEW')))
                    UNION ALL SELECT CONCAT('scope ',o.group_id,'/',o.object_code)
                    FROM iam_group_object o JOIN sys_object t ON t.code=o.object_code
                    LEFT JOIN iam_group_action a USING(group_id,object_code)
                    LEFT JOIN org_department d ON d.id=a.department_id
                    GROUP BY o.group_id,o.object_code,o.scope_type,t.parent_code
                    HAVING t.parent_code IS NOT NULL
                       OR (o.scope_type IS NULL)<>(COUNT(IF(a.action_code='VIEW',1,NULL))=0)
                       OR MAX(a.action_code='VIEW' AND (a.scope_type IS NOT NULL OR
                            (o.scope_type IN ('CUSTOM','CUSTOM_TREE'))<>(a.department_id IS NOT NULL)))
                       OR MAX(a.department_id IS NOT NULL AND (d.id IS NULL OR NOT d.enabled))
                       OR COUNT(DISTINCT IF(a.action_code='EDIT',COALESCE(a.scope_type,'FOLLOW'),NULL))>1
                    """)) {
                if (r.next()) throw new FlywayException("请核对存量目录、预置组或授权范围 " + r.getString(1));
            }
            s.execute("""
                    ALTER TABLE sys_object ADD icon VARCHAR(64), ADD icon_color CHAR(7),
                      ADD config_version BIGINT NOT NULL DEFAULT 1, ADD updated_by BIGINT, ADD updated_at DATETIME(6),
                      ADD CHECK ((icon IS NULL AND icon_color IS NULL) OR
                        (icon IS NOT NULL AND TRIM(icon)<>'' AND icon_color IS NOT NULL
                         AND icon_color IN ('#13BF83','#3370FF','#FF8800','#E5484D','#8055D9')))
                    """);
            s.execute("""
                    INSERT INTO sys_object_action(object_code,action_code,action_name,scope_kind,support_batch,sort_order,enabled)
                    SELECT o.code,'VIEW','查看',1,TRUE,1,TRUE FROM sys_object o
                    LEFT JOIN sys_object_action a ON a.object_code=o.code AND a.action_code='VIEW'
                    WHERE o.parent_code IS NULL AND a.object_code IS NULL
                    """);
        }
    }
}
