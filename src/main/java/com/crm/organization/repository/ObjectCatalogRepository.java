package com.crm.organization.repository;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Set;

@Repository
public class ObjectCatalogRepository {
    private final JdbcClient jdbc;

    public ObjectCatalogRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record Appearance(String code, String name, String parentCode, String icon, String iconColor,
                             long configVersion, Long updatedBy, java.time.LocalDateTime updatedAt) {}
    private static final String SETTINGS = """
            SELECT code,name,parent_code,icon,icon_color,config_version,updated_by,updated_at FROM sys_object
            """;

    public List<Appearance> appearances() {
        return jdbc.sql(SETTINGS).query(Appearance.class).list();
    }

    public Appearance appearance(String code, boolean lock) {
        return jdbc.sql(SETTINGS+" WHERE code=?"+(lock ? " FOR UPDATE" : "")).param(code)
                .query(Appearance.class).optional().orElseThrow(() ->
                    com.crm.common.exception.ApiErrors.notFound("对象不存在"));
    }

    public void update(String code, String icon, String color, long actor) {
        jdbc.sql("""
                UPDATE sys_object SET icon=?,icon_color=?,updated_by=?,updated_at=UTC_TIMESTAMP(6),
                  config_version=config_version+1 WHERE code=?
                """).params(icon,color,actor,code).update();
    }

    public record Entry(String code, String name, String tableName, String parentCode) {}
    public record Column(String tableName, String tableComment, String columnName, String columnComment) {}
    public record Reference(String tableName, String columnName, String targetTable, String deleteRule) {}

    public List<Entry> entries() {
        return jdbc.sql("""
                SELECT code, name, table_name, parent_code FROM sys_object
                WHERE LEFT(table_name, 4) = 'crm_' ORDER BY code
                """).query(Entry.class).list();
    }

    public List<Column> columns(Set<String> tables) {
        return jdbc.sql("""
                SELECT c.table_name, t.table_comment, c.column_name, c.column_comment
                FROM information_schema.columns c
                JOIN information_schema.tables t ON t.table_schema=c.table_schema AND t.table_name=c.table_name
                WHERE c.table_schema=DATABASE() AND c.table_name IN (:tables)
                  AND t.table_type='BASE TABLE' AND c.column_name<>'id'
                ORDER BY c.table_name, c.ordinal_position
                """).param("tables", tables).query(Column.class).list();
    }

    public List<Reference> references(Set<String> tables) {
        // V3 树形明细的 (master_id, parent_id) 引用 (master_id, id)，仅指向 id 的列表示父节点。
        return jdbc.sql("""
                SELECT k.table_name, k.column_name, k.referenced_table_name AS target_table, r.delete_rule
                FROM information_schema.key_column_usage k
                JOIN information_schema.referential_constraints r
                  ON r.constraint_schema=k.constraint_schema AND r.constraint_name=k.constraint_name
                  AND r.table_name=k.table_name
                WHERE k.table_schema=DATABASE() AND k.referenced_table_schema=DATABASE()
                  AND k.table_name IN (:tables) AND k.referenced_table_name IN (:tables)
                  AND k.referenced_column_name='id'
                ORDER BY k.table_name, k.column_name
                """).param("tables", tables).query(Reference.class).list();
    }
}
