package com.crm.organization.repository;

import com.crm.common.exception.ApiErrors;
import com.crm.common.web.Page;
import com.crm.organization.dto.PermissionGroups.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.*;

import static com.crm.organization.dto.PermissionGroups.SCOPES;
import static com.crm.organization.mapper.RoleMapper.EFFECTIVE_TYPE;

@Repository
public class PermissionGroupRepository {
    private final JdbcClient jdbc;
    private final JdbcTemplate batch;

    public PermissionGroupRepository(JdbcClient jdbc, JdbcTemplate batch) {
        this.jdbc = jdbc;
        this.batch = batch;
    }

    public Page<Summary> list(String keyword, Boolean enabled, int page, int size) {
        String where = " FROM iam_permission_group g WHERE (LOCATE(?,g.name)>0 OR LOCATE(?,g.code)>0) AND (? IS NULL OR g.enabled=?)";
        long total = jdbc.sql("SELECT COUNT(*)" + where).params(keyword, keyword, enabled, enabled).query(Long.class).single();
        var items = jdbc.sql("""
                SELECT g.id,g.code,g.name,g.enabled,
                  (SELECT COUNT(*) FROM iam_group_member m WHERE m.group_id=g.id) AS member_count,
                  (SELECT COUNT(*) FROM iam_group_object a WHERE a.group_id=g.id) AS object_count
                """ + where + " ORDER BY g.id DESC LIMIT ? OFFSET ?")
                .params(keyword, keyword, enabled, enabled, size, (long) page * size).query(Summary.class).list();
        return new Page<>(items, total, page, size);
    }

    public List<Target> objects(Map<String,List<String>> registry) {
        var catalog = new HashMap<String,List<Permission>>();
        jdbc.sql("""
                SELECT object_code,action_code,action_name,sort_order,scope_kind,support_batch,enabled
                FROM sys_object_action ORDER BY object_code,sort_order,action_code
                """).query(r -> {
            String code = r.getString(1), action = r.getString(2);
            var kind = switch (r.getInt(5)) {
                case 1 -> ScopeKind.VIEW;
                case 2 -> ScopeKind.INDEPENDENT;
                default -> ScopeKind.NONE;
            };
            boolean enabled = r.getBoolean(7) && registry.getOrDefault(code, List.of()).contains(action);
            catalog.computeIfAbsent(code, k -> new ArrayList<>()).add(new Permission(action, r.getString(3),
                    r.getInt(4), kind, kind == ScopeKind.NONE ? List.of() : SCOPES, r.getBoolean(6), enabled));
        });
        return jdbc.sql("SELECT code,name FROM sys_object WHERE parent_code IS NULL ORDER BY name,code")
                .query((r,i) -> {
                    var perms = catalog.getOrDefault(r.getString(1), List.of());
                    return new Target(r.getString(1), r.getString(2),
                            perms.stream().filter(Permission::enabled).map(Permission::actionCode).toList(), perms);
                }).list();
    }

    public String suggestedCode() {
        long n = jdbc.sql("SELECT COALESCE(MAX(id),0)+1 FROM iam_permission_group").query(Long.class).single();
        while (jdbc.sql("SELECT EXISTS(SELECT 1 FROM iam_permission_group WHERE code=?)")
                .param("authGroup" + n).query(Boolean.class).single()) n++;
        return "authGroup" + n;
    }

    public Page<MatrixRow> matrix(String object, String action, int page, int size) {
        long total = jdbc.sql("SELECT COUNT(*) FROM iam_permission_group").query(Long.class).single();
        var rows = jdbc.sql("""
                SELECT g.id,g.name,g.enabled,g.version,a.group_id IS NOT NULL AS checked,
                       (? NOT IN ('VIEW','CREATE') AND o.scope_type IS NULL) AS locked,
                       IF(a.action_code='VIEW',o.scope_type,a.scope_type) AS scope_type
                FROM iam_permission_group g
                LEFT JOIN iam_group_object o ON o.group_id=g.id AND o.object_code=?
                LEFT JOIN iam_group_action a ON a.group_id=g.id AND a.object_code=o.object_code AND a.action_code=?
                GROUP BY g.id,a.group_id,a.action_code,o.scope_type,a.scope_type
                ORDER BY g.id LIMIT ? OFFSET ?
                """).params(action, object, action, size, (long)page*size).query(MatrixRow.class).list();
        return new Page<>(rows, total, page, size);
    }

    private record Group(String code, String name, String description, boolean enabled, long version,
                         Long createdBy, LocalDateTime createdAt, Long updatedBy, LocalDateTime updatedAt) {}
    private record Rule(String objectCode, String actionCode, Scope scopeType, Long departmentId) {
        Object[] params(long group) {
            return new Object[]{group, objectCode, actionCode, scopeType == null ? null : scopeType.name(), departmentId};
        }
    }

    public Detail get(long id, boolean lock) {
        Group group = jdbc.sql("""
                SELECT code,name,description,enabled,version,created_by,created_at,updated_by,updated_at
                FROM iam_permission_group WHERE id=?
                """ + (lock ? " FOR UPDATE" : ""))
                .param(id).query(Group.class).optional().orElseThrow(() -> ApiErrors.notFound("权限组不存在"));
        var members = new Members(new TreeSet<>(), new TreeSet<>(), new TreeSet<>());
        jdbc.sql("SELECT employee_id,department_id,role_id FROM iam_group_member WHERE group_id=?").param(id)
                .query(r -> {
                    if (r.getObject(1) != null) members.employeeIds().add(r.getLong(1));
                    else if (r.getObject(2) != null) members.departmentIds().add(r.getLong(2));
                    else members.roleIds().add(r.getLong(3));
                });

        Config config = configs(Set.of(id), null).get(id);
        return new Detail(id, group.code, group.name, group.description, group.enabled, group.createdBy,
                group.createdAt, group.updatedBy, group.updatedAt, group.version, members, config.objectCodes(),
                config.actions(), references(members, config.actions()));
    }

    public List<Version> lockVersions(Set<Long> ids) {
        return jdbc.sql("SELECT id,version FROM iam_permission_group WHERE id IN (:ids) ORDER BY id FOR UPDATE")
                .param("ids",ids).query(Version.class).list();
    }

    // 单组详情读取所有对象，跨组操作只加载所选对象。历史指定部门按操作合并回显。
    public Map<Long,Config> configs(Set<Long> ids, String object) {
        var result = new HashMap<Long,Config>();
        ids.forEach(id -> result.put(id, new Config(new LinkedHashSet<>(), new ArrayList<>())));
        jdbc.sql("""
                SELECT o.group_id,o.object_code,a.action_code,
                       IF(a.action_code='VIEW',o.scope_type,a.scope_type) AS scope_type,a.department_id
                FROM iam_group_object o LEFT JOIN iam_group_action a USING(group_id,object_code)
                WHERE o.group_id IN (:ids) AND (:object IS NULL OR o.object_code=:object)
                ORDER BY o.group_id,o.object_code,a.action_code,a.department_id
                """).param("ids",ids).param("object",object).query(r -> {
            Config config = result.get(r.getLong(1));
            String code = r.getString(2), op = r.getString(3);
            config.objectCodes().add(code);
            if (op == null) return;
            var actions = config.actions();
            Action last = actions.isEmpty() ? null : actions.getLast();
            if (last == null || !last.objectCode().equals(code) || !last.actionCode().equals(op)) {
                String scope = r.getString(4);
                actions.add(new Action(code, op, scope == null ? null : Scope.valueOf(scope), new TreeSet<>()));
            }
            if (r.getObject(5) != null) actions.getLast().departmentIds().add(r.getLong(5));
        });
        return result;
    }

    public List<Ref> references(Members members, List<Action> actions) {
        Set<Long> departments = new TreeSet<>(members.departmentIds());
        actions.forEach(a -> departments.addAll(a.departmentIds()));
        var refs = new ArrayList<Ref>();
        addRefs(refs, members.employeeIds(), "SELECT 'EMPLOYEE',id,name,employment_status='ACTIVE' FROM org_employee");
        addRefs(refs, departments, "SELECT 'DEPARTMENT',id,name,enabled FROM org_department");
        addRefs(refs, members.roleIds(), "SELECT 'ROLE',id,name,enabled AND NOT is_builtin AND (" + EFFECTIVE_TYPE + ")=1 FROM iam_role r");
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

    public long save(Detail old, Input input, long actor) {
        long id;
        if (old == null) {
            var key = new GeneratedKeyHolder();
            jdbc.sql("""
                    INSERT INTO iam_permission_group(code,name,description,enabled,created_by,updated_by)
                    VALUES (?,?,?,?,?,?)
                    """).params(input.code, input.name.strip(), input.description, input.enabled, actor, actor).update(key);
            id = Objects.requireNonNull(key.getKey()).longValue();
        } else {
            id = old.id();
            jdbc.sql("""
                    UPDATE iam_permission_group SET name=?,description=?,enabled=?,updated_by=?,version=version+1 WHERE id=?
                    """).params(input.name.strip(), input.description, input.enabled, actor, id).update();
        }
        Members before = old == null ? new Members(Set.of(), Set.of(), Set.of()) : old.members();
        syncMembers(id, "employee_id", before.employeeIds(), input.members.employeeIds());
        syncMembers(id, "department_id", before.departmentIds(), input.members.departmentIds());
        syncMembers(id, "role_id", before.roleIds(), input.members.roleIds());
        return id;
    }

    public void updatePermissions(long id, Config old, Config config, long actor) {
        jdbc.sql("UPDATE iam_permission_group SET updated_by=?,version=version+1 WHERE id=?")
                .params(actor, id).update();
        syncPermissions(id, old, config);
    }

    public void syncPermissions(long id, Config old, Config config) {
        var before = old == null ? Map.<String,Scope>of() : scopes(old.objectCodes(), old.actions());
        var after = scopes(config.objectCodes(), config.actions());
        var changed = after.keySet().stream()
                .filter(k -> !before.containsKey(k) || before.get(k) != after.get(k))
                .map(k -> new Object[]{id,k,after.get(k) == null ? null : after.get(k).name()}).toList();
        var removedObjects = before.keySet().stream().filter(k -> !after.containsKey(k)).toList();
        if (!removedObjects.isEmpty()) jdbc.sql("DELETE FROM iam_group_object WHERE group_id=:id AND object_code IN (:codes)")
                .param("id",id).param("codes",removedObjects).update();
        if (!changed.isEmpty()) batch.batchUpdate("""
                INSERT INTO iam_group_object(group_id,object_code,scope_type) VALUES (?,?,?) AS new_row
                ON DUPLICATE KEY UPDATE scope_type=new_row.scope_type
                """, changed);
        var previous = rows(old == null ? List.of() : old.actions());
        var next = rows(config.actions());
        var removed = previous.stream().filter(r -> after.containsKey(r.objectCode) && !next.contains(r))
                .map(r -> r.params(id)).toList();
        var added = next.stream().filter(r -> !previous.contains(r)).map(r -> r.params(id)).toList();
        if (!removed.isEmpty()) batch.batchUpdate("""
                DELETE FROM iam_group_action WHERE group_id=? AND object_code=? AND action_code=?
                  AND scope_type <=> ? AND department_id <=> ?
                """, removed);
        if (!added.isEmpty()) batch.batchUpdate("""
                INSERT INTO iam_group_action(group_id,object_code,action_code,scope_type,department_id)
                VALUES (?,?,?,?,?)
                """, added);
    }

    private Map<String,Scope> scopes(Set<String> codes, List<Action> actions) {
        var views = new HashMap<String,Scope>();
        codes.forEach(c -> views.put(c,null));
        for (var a : actions) if (a.actionCode().equals("VIEW")) views.put(a.objectCode(),a.scopeType());
        return views;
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
            Scope scope = a.actionCode().equals("VIEW") ? null : a.scopeType();
            if (a.departmentIds().isEmpty()) rules.add(new Rule(a.objectCode(), a.actionCode(), scope, null));
            else for (long d : a.departmentIds()) rules.add(new Rule(a.objectCode(), a.actionCode(), scope, d));
        }
        return rules;
    }
}
