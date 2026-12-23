package com.crm.organization.service;

import com.crm.common.exception.ApiErrors;
import com.crm.common.web.Page;
import com.crm.organization.dto.EmployeeRequests.Search;
import com.crm.organization.dto.EmployeeRequests.SortBy;
import com.crm.organization.model.DepartmentScope;
import com.crm.organization.repository.EmployeeRepository;
import com.crm.organization.repository.RoleRepository;
import com.crm.organization.vo.EmployeeDetail;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.crm.organization.model.EmployeeModels.EmployeeType;
import org.springframework.web.server.ResponseStatusException;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

import static com.crm.organization.service.OrganizationAccess.*;

@Service
@Transactional(readOnly = true)
public class EmployeeQueries {
    private final JdbcClient jdbc;
    private final OrganizationAccess access;
    private final EmployeeRepository employees;
    private final RoleRepository roles;

    EmployeeQueries(JdbcClient jdbc, OrganizationAccess access, EmployeeRepository employees, RoleRepository roles) {
        this.jdbc = jdbc;
        this.access = access;
        this.employees = employees;
        this.roles = roles;
    }

    private static final String FROM = " FROM org_employee e LEFT JOIN iam_account a ON a.id=e.account_id WHERE 1=1 ";
    private static final String VISIBLE = """
             AND EXISTS (SELECT 1 FROM org_employee_department v
                         WHERE v.employee_id=e.id AND v.department_id IN (:visible))
            """;

    public record PageWatermark(boolean enabled, String size, String name, String phone) {}

    public PageWatermark pageWatermark(String login) {
        return jdbc.sql("""
                SELECT c.config_value->>'$.enabled' = 'true' AS enabled, c.config_value->>'$.size' AS size,
                       e.name, IF(e.phone_status, NULL, e.phone) AS phone
                FROM sys_config c CROSS JOIN org_employee e
                WHERE c.config_key='security.page_watermark' AND e.id=?
                  AND JSON_TYPE(c.config_value->'$.enabled')='BOOLEAN'
                  AND JSON_TYPE(c.config_value->'$.size')='STRING'
                """).param(access.employeeId(login)).query(PageWatermark.class).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                        "页面水印配置缺失或无效"));
    }

    public Page<Map<String, Object>> search(String login, Search q) {
        long actor = access.employeeId(login);
        var scope = access.scope(actor, EMPLOYEE_READ);
        boolean accounts = access.hasCompany(actor, ACCOUNT_READ);
        boolean grants = access.hasCompany(actor, ROLE_READ);
        boolean filterRoles = q.roleIds() != null && !q.roleIds().isEmpty();
        if (!accounts && (q.accountStatus() != null || q.activated() != null || q.sortBy() == SortBy.activated)) {
            throw ApiErrors.forbidden("无权按账号筛选或排序");
        }
        if (!grants && (q.roleId() != null || filterRoles || q.sortBy() == SortBy.roles)) {
            throw ApiErrors.forbidden("无权按角色筛选或排序");
        }

        var params = new HashMap<String, Object>();
        var where = new StringBuilder(FROM);
        if (q.departmentId() != null || !scope.company()) {
            // 只用一条任职记录同时满足授权和搜索条件。
            where.append(" AND EXISTS (SELECT 1 FROM org_employee_department v WHERE v.employee_id=e.id");
            if (!scope.company()) {
                params.put("visible", scope.departmentIds());
                where.append(" AND v.department_id IN (:visible)");
            }
            if (q.departmentId() != null) {
                params.put("dept", q.departmentId());
                where.append(Boolean.TRUE.equals(q.includeChildren()) ? """
                         AND v.department_id IN (WITH RECURSIVE tree AS (
                             SELECT id FROM org_department WHERE id=:dept
                             UNION DISTINCT SELECT d.id FROM org_department d JOIN tree t ON d.parent_id=t.id
                         ) SELECT id FROM tree)
                        """ : " AND v.department_id=:dept");
            }
            where.append(")");
        }
        if (q.keyword() != null && !q.keyword().isBlank()) {
            params.put("keyword", q.keyword().strip());
            where.append("""
                     AND (LOCATE(:keyword,e.name)>0 OR LOCATE(:keyword,e.employee_no)>0
                       OR LOCATE(:keyword,e.email)>0 OR (NOT e.phone_status AND LOCATE(:keyword,e.phone)>0))
                    """);
        }
        filter(where, params, "name", q.name(), "LOCATE(:name,e.name)>0");
        filter(where, params, "job", q.jobTitle(), "LOCATE(:job,e.job_title)>0");
        filter(where, params, "phone", q.phone(), "NOT e.phone_status AND LOCATE(:phone,e.phone)>0");
        filter(where, params, "outer", q.employeeType() == null ? null : q.employeeType() == EmployeeType.EXTERNAL, "e.is_outer=:outer");
        filter(where, params, "status", Objects.toString(q.status(), null), "e.employment_status=:status");
        filter(where, params, "account", Objects.toString(q.accountStatus(), null), "a.status=:account");
        filter(where, params, "activated", q.activated(), "COALESCE(a.activated,FALSE)=:activated");
        filter(where, params, "role", q.roleId(), "EXISTS (SELECT 1 FROM iam_employee_role g WHERE g.employee_id=e.id AND g.role_id=:role)");
        if (filterRoles) {
            filter(where, params, "roleIds", q.roleIds(), """
                    EXISTS (SELECT 1 FROM iam_employee_role g WHERE g.employee_id=e.id AND g.role_id IN (:roleIds))
                    """);
        }
        String column = switch (q.sortBy()) {
            case id -> "e.id";
            case name -> "e.name";
            case jobTitle -> "e.job_title";
            case employeeNo -> "e.employee_no";
            case entryDate -> "e.entry_date";
            case primaryDepartment -> """
                    (SELECT d.name FROM org_employee_department m JOIN org_department d ON d.id=m.department_id
                     WHERE m.employee_id=e.id AND m.is_primary%s)
                    """.formatted(scope.company() ? "" : " AND m.department_id IN (:visible)");
            case phone -> """
                    CASE WHEN e.phone_status OR e.phone IS NULL THEN NULL
                         WHEN CHAR_LENGTH(e.phone)<8 THEN '****'
                         ELSE CONCAT(LEFT(e.phone,3),'****',RIGHT(e.phone,4)) END
                    """;
            case roles -> """
                    (SELECT r.name FROM iam_employee_role g JOIN iam_role r ON r.id=g.role_id
                     WHERE g.employee_id=e.id ORDER BY r.id LIMIT 1)
                    """;
            case activated -> "a.activated";
        };
        long total = jdbc.sql("SELECT COUNT(*)" + where).params(params).query(Long.class).single();
        params.put("size", q.size());
        params.put("offset", (long) q.page() * q.size());
        String select = """
                SELECT e.id,e.employee_no,e.name,e.manager_id,e.job_title,e.employment_status,e.entry_date,
                    e.phone_status,IF(e.phone_status,NULL,e.phone) AS phone,e.email,e.is_outer
                """ + (accounts ? ",a.status,a.activated,a.activated_at" : "");
        var items = jdbc.sql(select + where + " ORDER BY " + column + " " + q.sortOrder()
                        + ", e.id LIMIT :size OFFSET :offset")
                .params(params).query((rs, n) -> row(rs, accounts)).list();
        if (!items.isEmpty()) enrich(items, scope, grants);
        return new Page<>(items, total, q.page(), q.size());
    }

    private static void filter(StringBuilder sql, Map<String, Object> params, String key, Object value, String clause) {
        if (value == null || (value instanceof String s && s.isBlank())) return;
        params.put(key, value);
        sql.append(" AND ").append(clause);
    }

    static String maskPhone(String phone) {
        if (phone == null) return null;
        return phone.length() < 8 ? "****" : phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }

    private Map<String, Object> row(ResultSet rs, boolean accounts) throws SQLException {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", rs.getLong("id"));
        item.put("employeeNo", rs.getString("employee_no"));
        item.put("name", rs.getString("name"));
        item.put("managerId", rs.getObject("manager_id", Long.class));
        item.put("managerName", null);
        item.put("jobTitle", rs.getString("job_title"));
        item.put("employmentStatus", rs.getString("employment_status"));
        item.put("entryDate", rs.getObject("entry_date", LocalDate.class));
        item.put("phone", maskPhone(rs.getString("phone")));
        item.put("phoneHidden", rs.getBoolean("phone_status"));
        item.put("email", rs.getString("email"));
        item.put("employeeType", rs.getBoolean("is_outer") ? "EXTERNAL" : "INTERNAL");
        if (accounts) {
            item.put("accountStatus", rs.getString("status"));
            item.put("activated", rs.getBoolean("activated"));
            item.put("activatedAt", rs.getObject("activated_at", LocalDateTime.class));
        }
        return item;
    }

    public record Ref(long id, String name) {}
    private record Link(long employee, Ref ref, boolean primary) {}

    private void enrich(List<Map<String, Object>> items, DepartmentScope scope, boolean grants) {
        var ids = items.stream().map(i -> (Long) i.get("id")).toList();
        var managers = items.stream().map(i -> (Long) i.get("managerId")).filter(Objects::nonNull).distinct().toList();
        var names = managerNames(managers, scope);
        Map<Long, Ref> primary = new HashMap<>();
        Map<Long, List<Ref>> additional = new HashMap<>(), assigned = new HashMap<>();
        jdbc.sql("""
                SELECT m.employee_id,d.id,d.name,m.is_primary FROM org_employee_department m
                JOIN org_department d ON d.id=m.department_id WHERE m.employee_id IN (:ids)
                ORDER BY d.sort_order,d.id
                """).param("ids", ids).query((r,n) -> new Link(r.getLong(1),
                new Ref(r.getLong(2), r.getString(3)), r.getBoolean(4))).list().forEach(link -> {
            if (!scope.includes(link.ref.id)) return;
            if (link.primary) primary.put(link.employee, link.ref);
            else additional.computeIfAbsent(link.employee, k -> new ArrayList<>()).add(link.ref);
        });
        if (grants) {
            jdbc.sql("""
                    SELECT DISTINCT g.employee_id,r.id,r.name FROM iam_employee_role g
                    JOIN iam_role r ON r.id=g.role_id WHERE g.employee_id IN (:ids) ORDER BY r.id
                    """).param("ids", ids).query((r,n) -> new Link(r.getLong(1),
                    new Ref(r.getLong(2), r.getString(3)), false)).list().forEach(link ->
                    assigned.computeIfAbsent(link.employee, k -> new ArrayList<>()).add(link.ref));
        }
        for (var item : items) {
            long id = (long) item.get("id");
            item.put("managerName", names.get(item.get("managerId")));
            item.put("primaryDepartment", primary.get(id));
            item.put("additionalDepartments", additional.getOrDefault(id, List.of()));
            if (grants) item.put("roles", assigned.getOrDefault(id, List.of()));
        }
    }

    private Map<Long, String> managerNames(List<Long> ids, DepartmentScope scope) {
        Map<Long, String> names = new HashMap<>();
        if (ids.isEmpty()) return names;
        var query = jdbc.sql("SELECT e.id,e.name FROM org_employee e WHERE e.id IN (:ids)"
                + (scope.company() ? "" : VISIBLE)).param("ids", ids);
        if (!scope.company()) query.param("visible", scope.departmentIds());
        query.query((r,n) -> new Ref(r.getLong(1), r.getString(2))).list().forEach(ref -> names.put(ref.id, ref.name));
        return names;
    }

    public EmployeeDetail get(String login, long id) {
        long actor = access.employeeId(login);
        return detail(actor, id, access.scope(actor, EMPLOYEE_READ));
    }

    // 写入回执不扩大读取范围。只有写权限时仅确认员工 ID。
    EmployeeDetail afterWrite(long actor, long id) {
        DepartmentScope scope;
        try {
            scope = access.scope(actor, EMPLOYEE_READ);
        } catch (ResponseStatusException ex) {
            if (ex.getStatusCode().value() != 403) throw ex;
            return EmployeeDetail.receipt(id);
        }
        if (!scope.company() && employees.findVisibleById(id, scope).isEmpty()) return EmployeeDetail.receipt(id);
        return detail(actor, id, scope);
    }

    EmployeeDetail detail(long actor, long id, DepartmentScope scope) {
        var profile = employees.findVisibleById(id, scope)
                .orElseThrow(() -> ApiErrors.notFound("员工不存在或不在可见范围内"));
        var memberships = employees.findMemberships(id).stream().filter(m -> scope.includes(m.departmentId())).toList();
        String manager = profile.managerId() == null ? null : managerNames(List.of(profile.managerId()), scope).get(profile.managerId());
        Map<String, Object> summaries = new LinkedHashMap<>();
        if (access.hasCompany(actor, ROLE_READ)) summaries.put("roles", roles.findGrants(id));
        if (access.hasCompany(actor, ACCOUNT_READ)) {
            summaries.put("account", jdbc.sql("""
                    SELECT a.login_name,a.login_method,a.status,a.activated,a.activated_at,a.last_login_at
                    FROM iam_account a JOIN org_employee e ON a.id=e.account_id WHERE e.id=?
                    """).param(id).query(AccountInfo.class).optional().orElse(null));
        }
        return new EmployeeDetail(new EmployeeDetail.Profile(profile, manager), memberships, summaries);
    }

    public record AccountInfo(String loginName, String loginMethod, String status, boolean activated,
                              LocalDateTime activatedAt, LocalDateTime lastLoginAt) {}
    public record Summary(long totalEmployees, long activeEmployees, long activatedCount, long unactivatedCount,
                          long frozenCount, Long activationLimit, Long availableCount) {}

    public Summary summary(String login) {
        long actor = access.employeeId(login);
        access.requireCompany(actor, ACCOUNT_READ);
        var scope = access.scope(actor, EMPLOYEE_READ);
        var query = jdbc.sql("""
                SELECT COUNT(*),COUNT(IF(e.employment_status='ACTIVE',1,NULL)),
                       COUNT(IF(a.activated,1,NULL)),COUNT(IF(a.status='FROZEN',1,NULL))
                """ + FROM + (scope.company() ? "" : VISIBLE));
        if (!scope.company()) query.param("visible", scope.departmentIds());
        return query.query((r,n) -> new Summary(r.getLong(1), r.getLong(2), r.getLong(3),
                r.getLong(1) - r.getLong(3), r.getLong(4), null, null)).single();
    }
}
