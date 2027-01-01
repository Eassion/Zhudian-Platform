package db.migration;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.core.io.ClassPathResource;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.CRC32;

public class V9__object_actions extends BaseJavaMigration {
    private static final ClassPathResource ACTIONS = new ClassPathResource("db/actions-v9.tsv");

    @Override
    public Integer getChecksum() {
        try {
            var crc = new CRC32();
            crc.update(ACTIONS.getContentAsString(StandardCharsets.UTF_8).replace("\r","").getBytes(StandardCharsets.UTF_8));
            return (int) crc.getValue();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void migrate(Context context) throws Exception {
        var c = context.getConnection();
        var templates = new HashMap<String,Long>();
        var rows = ACTIONS.getContentAsString(StandardCharsets.UTF_8).lines().map(l -> l.split("\t",-1)).toList();
        try (var s = c.createStatement()) {
            try (var rs = s.executeQuery("SELECT system_key,id FROM iam_permission_group WHERE system_key IS NOT NULL")) {
                while (rs.next()) templates.put(rs.getString(1), rs.getLong(2));
            }
            var masters = new HashSet<String>();
            try (var rs = s.executeQuery("SELECT code FROM sys_object WHERE parent_code IS NULL")) {
                while (rs.next()) masters.add(rs.getString(1));
            }
            if (rows.size()!=1805 || rows.stream().anyMatch(r -> !masters.contains(r[0])))
                throw new IllegalStateException("操作清单与主对象目录不匹配");
            s.execute("ALTER TABLE sys_object_action ADD requires_view BOOLEAN NOT NULL DEFAULT TRUE");
            s.execute("UPDATE sys_object_action SET requires_view=FALSE WHERE action_code='VIEW'");
            s.execute("""
                    ALTER TABLE sys_object_action ALTER COLUMN requires_view DROP DEFAULT,
                      ADD CHECK (requires_view IN (0,1) AND (action_code<>'VIEW' OR NOT requires_view))
                    """);
            // 先回填存量组，再写模板，避免把模板 VIEW 误认为旧授权。
            try (var insert = c.prepareStatement("""
                    INSERT INTO sys_object_action(object_code,action_code,action_name,sort_order,
                      scope_kind,requires_view,support_batch,enabled) VALUES(?,?,?,?,?,?,?,?)
                    """)) {
                int order = 2;
                for (String[] row : rows) {
                    String code = row[0], op = row[1];
                    if (op.equals("VIEW")) { order = 2; continue; }
                    if (code.equals("expContract3X") && op.equals("EDIT")) continue;
                    boolean read = op.equals("LIST") || op.equals("DETAIL");
                    boolean create = op.equals("CREATE");
                    insert.setString(1,code);
                    insert.setString(2,op);
                    insert.setString(3,row[2]);
                    insert.setInt(4,++order);
                    insert.setInt(5,create ? 3 : 2);
                    insert.setBoolean(6,!create);
                    insert.setBoolean(7,read);
                    insert.setBoolean(8,read && (code.equals("expContract3X")
                            || code.equals("paymentApp3X") && op.equals("LIST")));
                    insert.addBatch();
                }
                insert.executeBatch();
            }
            s.execute("""
                    INSERT INTO iam_group_action(group_id,object_code,action_code)
                    SELECT DISTINCT v.group_id,v.object_code,p.action_code FROM iam_group_action v
                    JOIN sys_object_action a USING(object_code,action_code)
                    JOIN sys_object_action p ON p.object_code=v.object_code AND p.enabled
                    WHERE v.action_code='VIEW' AND a.enabled AND p.action_code IN ('LIST','DETAIL')
                    """);
            s.execute("""
                    UPDATE iam_permission_group g SET version=version+1 WHERE EXISTS
                      (SELECT 1 FROM iam_group_action a WHERE a.group_id=g.id AND a.action_code IN ('LIST','DETAIL'))
                    """);
            try (var view = c.prepareStatement("INSERT INTO iam_group_object(group_id,object_code,scope_type) VALUES(?,?,?)")) {
                for (String[] row : rows) {
                    if (!row[1].equals("VIEW") || row[3].equals("-")) continue;
                    for (String pair : row[3].split(",")) {
                        String[] parts = pair.split("=");
                        view.setLong(1,templates.get(parts[0]));
                        view.setString(2,row[0]);
                        view.setString(3,parts[1]);
                        view.addBatch();
                    }
                }
                view.executeBatch();
            }
            s.execute("""
                    INSERT INTO iam_group_action(group_id,object_code,action_code)
                    SELECT o.group_id,o.object_code,'VIEW' FROM iam_group_object o
                    JOIN iam_permission_group g ON g.id=o.group_id WHERE g.system_key IS NOT NULL
                    """);
        }
    }
}
