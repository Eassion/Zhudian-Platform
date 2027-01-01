package com.crm.organization.repository;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Set;

@Repository
public class DepartmentRelations {
    public record Member(long employee, long department, boolean primary, boolean active) {}
    public record Link(long department, long employee) {}
    public record Grant(long id, long department, long employee, long role, String scope) {}
    public record GroupLink(long groupId, long departmentId, String objectCode, String actionCode, String scopeType) {}
    public record Snapshot(List<Member> members, List<Link> managers, List<Link> followers,
                           List<Long> roles, List<Grant> grants, List<GroupLink> groups) {
        public static Snapshot empty() {
            return new Snapshot(List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
        }
    }

    private final JdbcClient jdbc;

    public DepartmentRelations(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Snapshot read(Set<Long> ids) {
        var members = jdbc.sql("""
                SELECT a.employee_id,a.department_id,a.is_primary,e.employment_status='ACTIVE'
                FROM org_employee_department a JOIN org_employee e ON e.id=a.employee_id
                WHERE a.department_id IN (:ids) ORDER BY a.employee_id,a.department_id
                """).param("ids", ids).query((r,i) -> new Member(r.getLong(1), r.getLong(2),
                        r.getBoolean(3), r.getBoolean(4))).list();
        var managers = jdbc.sql("""
                SELECT department_id,employee_id FROM org_department_manager
                WHERE department_id IN (:ids) ORDER BY department_id,employee_id
                """).param("ids", ids).query((r,i) -> new Link(r.getLong(1),r.getLong(2))).list();
        var followers = jdbc.sql("""
                SELECT department_id,follower_id FROM org_department_follow_up
                WHERE department_id IN (:ids) ORDER BY department_id,follower_id
                """).param("ids", ids).query((r,i) -> new Link(r.getLong(1),r.getLong(2))).list();
        var roles = jdbc.sql("SELECT id FROM iam_role WHERE department_id IN (:ids) ORDER BY id")
                .param("ids", ids).query(Long.class).list();
        var grants = jdbc.sql("""
                SELECT id,department_id,employee_id,role_id,scope_type FROM iam_employee_role
                WHERE department_id IN (:ids) ORDER BY id
                """).param("ids", ids).query((r,i) -> new Grant(r.getLong(1),r.getLong(2),
                        r.getLong(3),r.getLong(4),r.getString(5))).list();
        var groups = jdbc.sql("""
                SELECT group_id,department_id,NULL AS object_code,NULL AS action_code,NULL AS scope_type
                FROM iam_group_member WHERE department_id IN (:ids)
                UNION ALL
                SELECT a.group_id,a.department_id,a.object_code,a.action_code,COALESCE(a.scope_type,o.scope_type)
                FROM iam_group_action a JOIN iam_group_object o USING(group_id,object_code)
                WHERE department_id IN (:ids) ORDER BY group_id,department_id,object_code,action_code,scope_type
                """).param("ids", ids).query(GroupLink.class).list();
        return new Snapshot(members, managers, followers, roles, grants, groups);
    }

    public void moveChild(long id, long parent, int order, long actor) {
        jdbc.sql("UPDATE org_department SET parent_id=?,sort_order=?,updated_by=? WHERE id=?")
                .params(parent, order, actor, id).update();
    }

    private void touchGroups(Set<Long> ids, long actor) {
        jdbc.sql("""
                UPDATE iam_permission_group SET version=version+1,updated_by=:actor WHERE id IN (
                    SELECT group_id FROM iam_group_member WHERE department_id IN (:ids)
                    UNION SELECT group_id FROM iam_group_action WHERE department_id IN (:ids))
                """).param("actor",actor).param("ids",ids).update();
    }

    public void merge(long source, long target, long actor) {
        touchGroups(Set.of(source), actor);
        // 同一员工在两边都有任职时，主部门优先。都是兼职则保留目标记录。
        jdbc.sql("""
                DELETE t FROM org_employee_department t JOIN org_employee_department s
                  ON s.employee_id=t.employee_id
                WHERE t.department_id=? AND s.department_id=? AND s.is_primary
                """).params(target, source).update();
        jdbc.sql("""
                DELETE s FROM org_employee_department s JOIN org_employee_department t
                  ON s.employee_id=t.employee_id
                WHERE s.department_id=? AND t.department_id=?
                """).params(source, target).update();
        jdbc.sql("UPDATE org_employee_department SET department_id=? WHERE department_id=?")
                .params(target, source).update();
        jdbc.sql("""
                INSERT INTO org_department_manager(department_id,employee_id)
                SELECT ?,m.employee_id FROM org_department_manager m
                JOIN org_employee e ON e.id=m.employee_id AND e.employment_status='ACTIVE'
                JOIN org_employee_department a ON a.employee_id=m.employee_id AND a.department_id=?
                WHERE m.department_id=? ON DUPLICATE KEY UPDATE department_id=?
                """).params(target, target, source, target).update();
        jdbc.sql("""
                INSERT INTO org_department_follow_up(department_id,follower_id)
                SELECT ?,follower_id FROM org_department_follow_up WHERE department_id=?
                ON DUPLICATE KEY UPDATE department_id=?
                """).params(target, source, target).update();
        jdbc.sql("UPDATE iam_role SET department_id=?,updated_by=?,version=version+1 WHERE department_id=?")
                .params(target, actor, source).update();
        jdbc.sql("""
                DELETE s FROM iam_employee_role s JOIN iam_employee_role t
                  ON t.employee_id=s.employee_id AND t.role_id=s.role_id AND t.scope_type=s.scope_type
                WHERE s.department_id=? AND t.department_id=?
                """).params(source, target).update();
        jdbc.sql("UPDATE iam_employee_role SET department_id=? WHERE department_id=?").params(target, source).update();
        // 只移动原部门引用。目标已有完全相同的配置时先消重。
        jdbc.sql("""
                DELETE s FROM iam_group_member s JOIN iam_group_member t ON t.group_id=s.group_id
                WHERE s.department_id=? AND t.department_id=?
                """).params(source, target).update();
        jdbc.sql("""
                DELETE s FROM iam_group_action s JOIN iam_group_action t
                  ON t.group_id=s.group_id AND t.object_code=s.object_code
                 AND t.action_code=s.action_code AND t.scope_type <=> s.scope_type
                WHERE s.department_id=? AND t.department_id=?
                """).params(source, target).update();
        jdbc.sql("UPDATE iam_group_member SET department_id=? WHERE department_id=?").params(target,source).update();
        jdbc.sql("UPDATE iam_group_action SET department_id=? WHERE department_id=?").params(target,source).update();
        jdbc.sql("UPDATE org_department SET updated_by=?,updated_at=UTC_TIMESTAMP(6) WHERE id=?")
                .params(actor, target).update();
    }

    public void disable(Set<Long> ids, Long receiver, long actor) {
        touchGroups(ids, actor);
        jdbc.sql("DELETE FROM org_department_manager WHERE department_id IN (:ids)").param("ids", ids).update();
        jdbc.sql("DELETE FROM iam_employee_role WHERE department_id IN (:ids)").param("ids", ids).update();
        jdbc.sql("DELETE FROM iam_group_member WHERE department_id IN (:ids)").param("ids", ids).update();
        // 最后一个查看部门被移除时，同对象依赖查看的操作一并撤销。
        jdbc.sql("""
                UPDATE iam_group_object o
                JOIN iam_group_action v ON v.group_id=o.group_id AND v.object_code=o.object_code
                    AND v.action_code='VIEW' AND v.department_id IN (:ids)
                LEFT JOIN iam_group_action keep_view ON keep_view.group_id=o.group_id
                    AND keep_view.object_code=o.object_code AND keep_view.action_code='VIEW'
                    AND keep_view.department_id NOT IN (:ids)
                SET o.scope_type=NULL WHERE keep_view.group_id IS NULL
                """).param("ids", ids).update();
        jdbc.sql("""
                DELETE a FROM iam_group_action a JOIN iam_group_object o USING(group_id,object_code)
                JOIN iam_group_action v ON v.group_id=a.group_id AND v.object_code=a.object_code
                JOIN sys_object_action p ON p.object_code=a.object_code AND p.action_code=a.action_code
                WHERE o.scope_type IS NULL AND v.action_code='VIEW' AND v.department_id IN (:ids)
                    AND p.requires_view
                """).param("ids", ids).update();
        jdbc.sql("DELETE FROM iam_group_action WHERE department_id IN (:ids)").param("ids", ids).update();
        if (receiver != null) {
            // 仅转接在职主属员工。先移除其在接收部门的重复兼职，再移动主部门记录。
            jdbc.sql("""
                    DELETE t FROM org_employee_department t
                    JOIN org_employee_department s ON s.employee_id=t.employee_id
                    JOIN org_employee e ON e.id=s.employee_id
                    WHERE t.department_id=:target AND s.department_id IN (:ids)
                      AND s.is_primary AND e.employment_status='ACTIVE'
                    """).param("target", receiver).param("ids", ids).update();
            jdbc.sql("""
                    UPDATE org_employee_department s JOIN org_employee e ON e.id=s.employee_id
                    SET s.department_id=:target WHERE s.department_id IN (:ids)
                      AND s.is_primary AND e.employment_status='ACTIVE'
                    """).param("target", receiver).param("ids", ids).update();
        }
        jdbc.sql("DELETE FROM org_employee_department WHERE department_id IN (:ids)").param("ids", ids).update();
        jdbc.sql("UPDATE org_department SET enabled=FALSE,updated_by=:actor WHERE id IN (:ids)")
                .param("actor", actor).param("ids", ids).update();
    }
}
