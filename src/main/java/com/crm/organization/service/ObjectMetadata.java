package com.crm.organization.service;

import com.crm.organization.dto.ObjectCatalog.*;
import com.crm.organization.repository.ObjectCatalogRepository;
import com.crm.organization.repository.ObjectCatalogRepository.Column;
import com.crm.organization.repository.ObjectCatalogRepository.Entry;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

record ObjectMetadata(Info info, List<Field> fields, Relations relations) {
    static Map<String, ObjectMetadata> load(ObjectCatalogRepository repository, List<Entry> entries) {
        if (entries.isEmpty()) return Map.of();
        var tables = new HashMap<String, Builder>();
        for (Entry entry : entries) tables.put(entry.tableName(), new Builder(entry));
        for (Column column : repository.columns(tables.keySet())) {
            Builder table = tables.get(column.tableName());
            if (table == null) throw unavailable();
            table.add(column);
        }
        for (var ref : repository.references(tables.keySet())) {
            Builder source = tables.get(ref.tableName());
            Builder target = tables.get(ref.targetTable());
            if (source == null || target == null) throw unavailable();
            Field field = source.byColumn.get(ref.columnName());
            if (field == null) throw unavailable();
            source.upstream.add(relation(target.entry, field, ref.deleteRule()));
            target.downstream.add(relation(source.entry, field, ref.deleteRule()));
        }
        var result = new HashMap<String, ObjectMetadata>();
        for (Builder table : tables.values()) result.put(table.entry.code(), table.build());
        return Map.copyOf(result);
    }

    private static Relation relation(Entry other, Field field, String deleteRule) {
        String type = field.fieldType();
        if (type != null && type.contains("(")) type = type.substring(0, type.indexOf('('));
        return new Relation(other.code(), other.name(), type, field.name(), field.apiName(), deleteRule);
    }

    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "业务对象目录与表结构不一致");
    }

    private static final class Builder {
        final Entry entry;
        final List<Field> fields = new ArrayList<>();
        final Map<String, Field> byColumn = new HashMap<>();
        final List<Relation> upstream = new ArrayList<>();
        final List<Relation> downstream = new ArrayList<>();
        Info info;
        Field sourceDocument;

        Builder(Entry entry) {
            this.entry = entry;
        }

        void add(Column column) {
            if (info == null) {
                String[] table = column.tableComment().split(" · ", 3);
                String type = table.length == 3 ? table[1] : null;
                info = new Info(entry.code(), entry.name(), type, entry.parentCode(),
                        null, null, null, null, null, null, null, null);
            }
            String[] parts = column.columnComment().split(" · ", 3);
            boolean matter = entry.code().equals("accountingMatter");
            if (matter && parts[0].equals("来源单据")) {
                // 一个逻辑字段对应 11 个外键。字段页只展示一次，关联页仍按列查找。
                if (sourceDocument == null) {
                    sourceDocument = new Field("来源单据", "动态关系", null, null, null);
                    fields.add(sourceDocument);
                }
                byColumn.put(column.columnName(), sourceDocument);
                return;
            }
            String apiName = !matter && parts.length == 3 ? parts[2] : null;
            Field field = new Field(parts[0], parts.length >= 2 ? parts[1] : null, apiName,
                    null, apiName == null ? null : apiName.equals("name"));
            fields.add(field);
            byColumn.put(column.columnName(), field);
        }

        ObjectMetadata build() {
            if (info == null) throw unavailable();
            return new ObjectMetadata(info, List.copyOf(fields),
                    new Relations(List.copyOf(upstream), List.copyOf(downstream)));
        }
    }
}
