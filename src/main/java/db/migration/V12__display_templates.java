package db.migration;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.util.*;

public class V12__display_templates extends BaseJavaMigration {
    private record Key(String object, String action) {}

    @Override
    public void migrate(Context context) throws Exception {
        var templates = new LinkedHashMap<String,Map<Key,String>>();
        String data = new ClassPathResource("db/actions-v9.tsv").getContentAsString(StandardCharsets.UTF_8);
        for (var line : data.lines().toList()) {
            var row = line.split("\t");
            if (row[3].equals("-")) continue;
            for (String pair : row[3].split(",")) {
                var item = pair.split("=");
                templates.computeIfAbsent(item[0], k -> new LinkedHashMap<>())
                        .put(new Key(row[0],row[1]),item[1]);
            }
        }
        for (var entry : templates.entrySet()) apply(context.getConnection(),entry.getKey(),entry.getValue());
    }

    private void apply(Connection connection, String systemKey, Map<Key,String> template) throws Exception {
        long id;
        boolean pristine;
        try (var q = connection.prepareStatement("""
                SELECT id,version=1 AND NOT enabled AND updated_by IS NULL AND description IS NULL
                  AND (system_key,sort_order,code,name) IN (
                    ('ENTERPRISE_OWNER',10,'ent_manager','企业负责人'),
                    ('ENTERPRISE_ADMIN',20,'ent_admin','企业管理员'),
                    ('EMPLOYEE',30,'employee','员工'),
                    ('DEPARTMENT_OWNER',40,'dept_manager','部门负责人'),
                    ('DEPARTMENT_ADMIN',50,'dept_admin','部门管理员'))
                  AND NOT EXISTS(SELECT 1 FROM iam_group_member m WHERE m.group_id=g.id)
                FROM iam_permission_group g WHERE system_key=? FOR UPDATE
                """)) {
            q.setString(1,systemKey);
            try (var rows=q.executeQuery()) {
                if (!rows.next()) throw new IllegalStateException("缺少预置组 "+systemKey);
                id=rows.getLong(1);
                pristine=rows.getBoolean(2);
            }
        }
        var missing = new LinkedHashMap<>(template);
        var differences = new ArrayList<Key>();
        try (var q = connection.prepareStatement("""
                SELECT o.object_code,a.action_code,o.scope_type,a.department_id,a.scope_type
                FROM iam_group_object o LEFT JOIN iam_group_action a USING(group_id,object_code)
                WHERE o.group_id=?
                """)) {
            q.setLong(1,id);
            try (var rs=q.executeQuery()) {
                while (rs.next()) {
                    var key = new Key(rs.getString(1),rs.getString(2));
                    String scope = missing.remove(key);
                    if (!"VIEW".equals(key.action) || scope==null || !scope.equals(rs.getString(3))
                            || rs.getObject(4)!=null || rs.getObject(5)!=null) differences.add(key);
                }
            }
        }
        if (!pristine || !differences.isEmpty() || missing.keySet().stream().anyMatch(k -> k.action.equals("VIEW"))) {
            LoggerFactory.getLogger(getClass()).warn("跳过非初始权限组 {} id={} 初始状态={} 差异={} 缺项={}",
                    systemKey,id,pristine,differences,missing.keySet());
            return;
        }
        try (var insert = connection.prepareStatement("""
                INSERT INTO iam_group_action(group_id,object_code,action_code,display_only) VALUES(?,?,?,TRUE)
                """)) {
            for (var key : missing.keySet()) {
                insert.setLong(1,id);
                insert.setString(2,key.object);
                insert.setString(3,key.action);
                insert.addBatch();
            }
            insert.executeBatch();
        }
        try (var q=connection.prepareStatement("UPDATE iam_permission_group SET version=version+1 WHERE id=?")) {
            q.setLong(1,id);
            q.executeUpdate();
        }
    }
}
