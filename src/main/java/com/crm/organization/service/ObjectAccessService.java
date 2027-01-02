package com.crm.organization.service;

import com.crm.common.exception.ApiErrors;
import com.crm.organization.dto.PermissionGroups.Scope;
import com.crm.organization.dto.PermissionGroups.Permission;
import com.crm.organization.repository.RoleRepository;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.stream.Collectors;

import static com.crm.organization.mapper.RoleMapper.EFFECTIVE_TYPE;

@Service
public class ObjectAccessService {
    public static final String CONTRACT = "expContract3X", PAYMENT = "paymentApp3X";
    private final OrganizationAccess access;
    private final RoleRepository roles;
    private final JdbcClient jdbc;

    ObjectAccessService(OrganizationAccess access, RoleRepository roles, JdbcClient jdbc) {
        this.access = access;
        this.roles = roles;
        this.jdbc = jdbc;
    }

    // 仅包含服务端生成的表达式。业务查询统一用 b 作为主表别名。
    public record Access(long employeeId, Map<String,Object> params, Map<String,String> predicates) {
        public String require(String action) {
            String sql = predicates.get(action);
            if (sql == null) throw ApiErrors.forbidden("缺少对象操作权限 " + action);
            return sql;
        }
    }

    private record Source(long groupId, Long grantId, Scope limitType, Long limitDept) {}
    private record Grant(long groupId, Long grantId, Scope limitType, Long limitDept,
                         String actionCode, Scope scopeType, Long departmentId) {
        Source source() { return new Source(groupId, grantId, limitType, limitDept); }
    }

    private List<Grant> grants(long employee, String object, boolean display) {
        // 直接成员和部门成员都没有额外上限。角色的每次授予必须分别保留其授权范围。
        return jdbc.sql("""
                SELECT DISTINCT g.id AS group_id,er.id AS grant_id,er.scope_type AS limit_type,
                       er.department_id AS limit_dept,a.action_code,
                       IF(a.action_code='VIEW',o.scope_type,a.scope_type) AS scope_type,a.department_id
                FROM iam_permission_group g
                JOIN iam_group_action a ON a.group_id=g.id AND a.object_code=:object
                JOIN iam_group_object o ON o.group_id=g.id AND o.object_code=a.object_code
                JOIN sys_object_action p ON p.object_code=a.object_code AND p.action_code=a.action_code AND IF(:display,p.config_enabled,p.enabled)
                JOIN iam_group_member m ON m.group_id=g.id
                LEFT JOIN org_employee_department ed ON ed.department_id=m.department_id AND ed.employee_id=:actor
                LEFT JOIN org_department d ON d.id=ed.department_id AND d.enabled
                LEFT JOIN iam_role r ON r.id=m.role_id AND r.enabled AND NOT r.is_builtin
                    AND (""" + EFFECTIVE_TYPE + """
                    )=1
                LEFT JOIN iam_employee_role er ON er.role_id=r.id AND er.employee_id=:actor
                LEFT JOIN org_department rd ON rd.id=er.department_id AND rd.enabled
                WHERE g.enabled AND (:display OR NOT a.display_only) AND (m.employee_id=:actor OR d.id IS NOT NULL
                      OR er.scope_type='COMPANY' OR rd.id IS NOT NULL)
                """).param("display",display).param("actor", employee).param("object", object).query(Grant.class).list();
    }

    Set<String> visibleActions(String login, String object, List<Permission> permissions) {
        long employee = access.employeeId(login);
        boolean admin = roles.isActiveAdministrator(employee);
        var visible = new HashSet<String>();
        var sources = new HashMap<Source,Set<String>>();
        if (!admin) {
            for (var grant : grants(employee,object,true)) {
                if (grant.actionCode.equals("VIEW") && grant.scopeType==null) continue;
                sources.computeIfAbsent(grant.source(),k -> new HashSet<>()).add(grant.actionCode);
            }
        }
        for (var p : permissions) {
            if (!p.enabled()) continue;
            if (admin || sources.values().stream().anyMatch(ops -> ops.contains(p.actionCode())
                    && (!p.requiresView() || ops.contains("VIEW")))) visible.add(p.actionCode());
        }
        return visible;
    }

    public Access resolve(String login, String object) {
        long employee = access.employeeId(login);
        var actions = jdbc.sql("""
                SELECT p.action_code FROM sys_object_action p JOIN sys_object o ON o.code=p.object_code
                LEFT JOIN sys_object_action v ON v.object_code=p.object_code AND v.action_code='VIEW'
                WHERE p.object_code=? AND o.parent_code IS NULL AND p.enabled AND (NOT p.requires_view OR v.enabled)
                """).param(object).query(String.class).list().stream()
                .filter(op -> ObjectActionCatalog.supported(object,op)).toList();
        if (actions.isEmpty()) throw ApiErrors.forbidden("未开放此对象");
        var params = new HashMap<String,Object>();
        params.put("actor", employee);
        var result = new HashMap<String,String>();
        if (roles.isActiveAdministrator(employee)) {
            actions.forEach(a -> result.put(a, "TRUE"));
            return new Access(employee, params, result);
        }
        var grants = grants(employee,object,false);
        if (grants.isEmpty()) return new Access(employee, params, result);

        Long primary = jdbc.sql("SELECT department_id FROM org_employee_department WHERE employee_id=? AND is_primary")
                .param(employee).query(Long.class).optional().orElse(null);
        var tree = access.enabledTree();
        var bySource = grants.stream().collect(Collectors.groupingBy(Grant::source));
        for (var entry : bySource.entrySet()) {
            Source source = entry.getKey();
            var limits = new HashMap<String,Set<String>>();
            for (var row : entry.getValue()) {
                if (row.scopeType == null) {
                    // 继承操作在下方与同一来源的查看范围求交。缺失查看范围不产生授权。
                    if (!row.actionCode.equals("VIEW"))
                        limits.computeIfAbsent(row.actionCode, k -> new LinkedHashSet<>()).add("TRUE");
                    continue;
                }
                Long root = switch (row.scopeType) {
                    case DEPARTMENT, DEPARTMENT_TREE -> primary;
                    default -> row.departmentId;
                };
                limits.computeIfAbsent(row.actionCode, k -> new LinkedHashSet<>())
                        .add(condition(row.scopeType, root, tree, params));
            }
            if (!limits.containsKey("VIEW")) continue;
            String view = "(" + String.join(" OR ", limits.get("VIEW")) + ")";
            if (source.grantId != null)
                view += " AND " + condition(source.limitType, source.limitDept, tree, params);
            for (String action : actions) {
                if (!limits.containsKey(action)) continue;
                String clause = action.equals("VIEW") ? view :
                        view + " AND (" + String.join(" OR ", limits.get(action)) + ")";
                result.merge(action, "(" + clause + ")", (a,b) -> a + " OR " + b);
            }
        }
        result.replaceAll((k,v) -> "(" + v + ")");
        return new Access(employee, params, result);
    }

    private String condition(Scope type, Long root, Map<Long,List<Long>> tree, Map<String,Object> params) {
        if (type == Scope.COMPANY) return "TRUE";
        if (type == Scope.SELF) return "b.owner_id=:actor";
        if (root == null || !tree.containsKey(root)) return "FALSE";
        boolean subtree = type == Scope.DEPARTMENT_TREE || type == Scope.CUSTOM_TREE;
        String key = (subtree ? "tree" : "dept") + root;
        params.computeIfAbsent(key, k -> subtree
                ? OrganizationAccess.descendants(new ArrayDeque<>(List.of(root)), tree) : Set.of(root));
        return "b.dept_id IN (:" + key + ")";
    }
}
