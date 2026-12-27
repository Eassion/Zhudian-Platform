package com.crm.organization.repository;

import com.crm.common.exception.ApiErrors;
import com.crm.common.web.Page;
import com.crm.organization.dto.PermissionGroups.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

import java.util.*;

@Repository
public class PermissionGroupRepository {
    private final JdbcClient jdbc;
    private final JdbcTemplate batch;

    public PermissionGroupRepository(JdbcClient jdbc, JdbcTemplate batch) {
        this.jdbc = jdbc;
        this.batch = batch;
    }

    public Page<Summary> list(String keyword, Boolean enabled, int page, int size) {
        String where = " FROM iam_permission_group g WHERE LOCATE(?,g.name)>0 AND (? IS NULL OR g.enabled=?)";
        long total = jdbc.sql("SELECT COUNT(*)" + where).params(keyword, enabled, enabled).query(Long.class).single();
        var items = jdbc.sql("""
                SELECT g.id,g.name,g.enabled,
                  (SELECT COUNT(*) FROM iam_group_member m WHERE m.group_id=g.id) AS member_count,
                  (SELECT COUNT(DISTINCT object_code) FROM iam_group_action a WHERE a.group_id=g.id) AS object_count
                """ + where + " ORDER BY g.id DESC LIMIT ? OFFSET ?")
                .params(keyword, enabled, enabled, size, (long) page * size).query(Summary.class).list();
        return new Page<>(items, total, page, size);
    }

    public List<Target> objects(Map<String,List<String>> registry) {
        return jdbc.sql("SELECT code,name FROM sys_object WHERE parent_code IS NULL ORDER BY name,code")
                .query((r,i) -> new Target(r.getString(1), r.getString(2),
                        registry.getOrDefault(r.getString(1), List.of()))).list();
    }

    private record Group(String name, boolean enabled) {}
    private record Rule(String objectCode, String actionCode, Scope scopeType, Long departmentId) {
        Object[] params(long group) { return new Object[]{group, objectCode, actionCode, scopeType.name(), departmentId}; }
    }

    public Detail get(long id, boolean lock) {
        Group group = jdbc.sql("SELECT name,enabled FROM iam_permission_group WHERE id=?" + (lock ? " FOR UPDATE" : ""))
                .param(id).query(Group.class).optional().orElseThrow(() -> ApiErrors.notFound("权限组不存在"));
        var members = new Members(new TreeSet<>(), new TreeSet<>(), new TreeSet<>());
        jdbc.sql("SELECT employee_id,department_id,role_id FROM iam_group_member WHERE group_id=?").param(id)
                .query(r -> {
                    if (r.getObject(1) != null) members.employeeIds().add(r.getLong(1));
                    else if (r.getObject(2) != null) members.departmentIds().add(r.getLong(2));
                    else members.roleIds().add(r.getLong(3));
                });

        var rules = jdbc.sql("""
                SELECT object_code,action_code,scope_type,department_id FROM iam_group_action
                WHERE group_id=? ORDER BY object_code,action_code,scope_type,department_id
                """).param(id).query(Rule.class).list();
        var grouped = new LinkedHashMap<Rule,Action>();
        for (Rule rule : rules) {
            var key = new Rule(rule.objectCode, rule.actionCode, rule.scopeType, null);
            var action = grouped.computeIfAbsent(key,
                    k -> new Action(k.objectCode, k.actionCode, k.scopeType, new TreeSet<>()));
            if (rule.departmentId != null) action.departmentIds().add(rule.departmentId);
        }
        var actions = List.copyOf(grouped.values());
        return new Detail(id, group.name, group.enabled, members, actions, references(members, actions));
    }

    public List<Ref> references(Members members, List<Action> actions) {
        Set<Long> departments = new TreeSet<>(members.departmentIds());
        actions.forEach(a -> departments.addAll(a.departmentIds()));
        var refs = new ArrayList<Ref>();
        addRefs(refs, members.employeeIds(), "SELECT 'EMPLOYEE',id,name,employment_status='ACTIVE' FROM org_employee");
        addRefs(refs, departments, "SELECT 'DEPARTMENT',id,name,enabled FROM org_department");
        addRefs(refs, members.roleIds(), "SELECT 'ROLE',id,name,enabled AND NOT is_builtin FROM iam_role");
        if (refs.size() != members.employeeIds().size() + departments.size() + members.roleIds().size())
            throw ApiErrors.conflict("员工、部门或角色不存在");
        return refs;
    }

    private void addRefs(List<Ref> refs, Set<Long> ids, String select) {
        if (!ids.isEmpty()) refs.addAll(jdbc.sql(select + " WHERE id IN (:ids) ORDER BY id").param("ids", ids)
                .query((r,i) -> new Ref(r.getString(1), r.getLong(2), r.getString(3), r.getBoolean(4))).list());
    }

    public void delete(long id) {
        jdbc.sql("DELETE FROM iam_permission_group WHERE id=?").param(id).update();
    }

    public long save(Detail old, Input input) {
        long id;
        if (old == null) {
            var key = new GeneratedKeyHolder();
            jdbc.sql("INSERT INTO iam_permission_group(name,enabled) VALUES (?,?)")
                    .params(input.name(), input.enabled()).update(key);
            id = Objects.requireNonNull(key.getKey()).longValue();
        } else {
            id = old.id();
            jdbc.sql("UPDATE iam_permission_group SET name=?,enabled=? WHERE id=?")
                    .params(input.name(), input.enabled(), id).update();
        }
        Members before = old == null ? new Members(Set.of(), Set.of(), Set.of()) : old.members();
        syncMembers(id, "employee_id", before.employeeIds(), input.members().employeeIds());
        syncMembers(id, "department_id", before.departmentIds(), input.members().departmentIds());
        syncMembers(id, "role_id", before.roleIds(), input.members().roleIds());

        var previous = rows(old == null ? List.of() : old.actions());
        var next = rows(input.actions());
        var removed = previous.stream().filter(r -> !next.contains(r)).map(r -> r.params(id)).toList();
        var added = next.stream().filter(r -> !previous.contains(r)).map(r -> r.params(id)).toList();
        if (!removed.isEmpty()) batch.batchUpdate("""
                DELETE FROM iam_group_action WHERE group_id=? AND object_code=? AND action_code=?
                  AND scope_type=? AND department_id <=> ?
                """, removed);
        if (!added.isEmpty()) batch.batchUpdate("""
                INSERT INTO iam_group_action(group_id,object_code,action_code,scope_type,department_id)
                VALUES (?,?,?,?,?)
                """, added);
        return id;
    }

    private void syncMembers(long group, String column, Set<Long> before, Set<Long> after) {
        var removed = new HashSet<>(before);
        removed.removeAll(after);
        if (!removed.isEmpty()) jdbc.sql("DELETE FROM iam_group_member WHERE group_id=:g AND " + column + " IN (:ids)")
                .param("g", group).param("ids", removed).update();
        var added = after.stream().filter(id -> !before.contains(id)).map(id -> new Object[]{group,id}).toList();
        if (!added.isEmpty()) batch.batchUpdate("INSERT INTO iam_group_member(group_id," + column + ") VALUES (?,?)", added);
    }

    private Set<Rule> rows(List<Action> actions) {
        var rules = new HashSet<Rule>();
        for (Action a : actions) {
            if (a.departmentIds().isEmpty()) rules.add(new Rule(a.objectCode(), a.actionCode(), a.scopeType(), null));
            else for (long d : a.departmentIds()) rules.add(new Rule(a.objectCode(), a.actionCode(), a.scopeType(), d));
        }
        return rules;
    }
}
