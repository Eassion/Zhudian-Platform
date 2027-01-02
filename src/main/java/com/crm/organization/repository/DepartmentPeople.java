package com.crm.organization.repository;

import com.crm.organization.vo.DepartmentDetail.Candidate;
import com.crm.organization.vo.DepartmentDetail.Person;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public class DepartmentPeople {
    private final JdbcClient jdbc;

    public DepartmentPeople(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public String name(Long id) {
        return id == null ? null : jdbc.sql("SELECT name FROM org_employee WHERE id=?")
                .param(id).query(String.class).optional().orElse(null);
    }

    public int level(long id) {
        return jdbc.sql("SELECT org_level FROM org_department_hierarchy WHERE id=?")
                .param(id).query(Integer.class).single();
    }

    public List<Person> managers(long id) {
        return jdbc.sql("""
                SELECT e.id,e.name FROM org_department_manager m
                JOIN org_employee e ON e.id=m.employee_id
                JOIN org_employee_department d ON d.employee_id=e.id AND d.department_id=m.department_id
                WHERE m.department_id=? AND e.identity_kind='PERSON' AND e.employment_status='ACTIVE' ORDER BY e.id
                """).param(id).query((row, i) -> new Person(row.getLong(1), row.getString(2))).list();
    }

    public List<Candidate> candidates(long id, String keyword) {
        String match = keyword.strip();
        return jdbc.sql("""
                SELECT e.id,e.name,e.employee_no,d.is_primary FROM org_employee_department d
                JOIN org_employee e ON e.id=d.employee_id
                WHERE d.department_id=? AND e.identity_kind='PERSON' AND e.employment_status='ACTIVE'
                  AND (LOCATE(?,e.name)>0 OR LOCATE(?,e.employee_no)>0)
                ORDER BY d.is_primary DESC,e.id
                """).params(id, match, match).query((row, i) -> new Candidate(
                row.getLong(1), row.getString(2), row.getString(3), row.getBoolean(4))).list();
    }

    public void replace(long id, List<Long> employees, long actor) {
        jdbc.sql("DELETE FROM org_department_manager WHERE department_id=?").param(id).update();
        for (long employee : employees) {
            jdbc.sql("INSERT INTO org_department_manager(department_id,employee_id) VALUES (?,?)")
                    .params(id, employee).update();
        }
        jdbc.sql("UPDATE org_department SET updated_by=?,updated_at=UTC_TIMESTAMP(6) WHERE id=?")
                .params(actor, id).update();
    }

    // 离职和调岗都在修改任职的同一事务里执行。
    public void clearInvalidManagers(long employee, long actor) {
        jdbc.sql("""
                UPDATE org_department d JOIN org_department_manager m ON d.id=m.department_id
                JOIN org_employee e ON e.id=m.employee_id
                LEFT JOIN org_employee_department a ON a.employee_id=e.id AND a.department_id=d.id
                SET d.updated_by=?, d.updated_at=UTC_TIMESTAMP(6)
                WHERE e.id=? AND (e.employment_status<>'ACTIVE' OR a.employee_id IS NULL)
                """).params(actor, employee).update();
        jdbc.sql("""
                DELETE m FROM org_department_manager m JOIN org_employee e ON e.id=m.employee_id
                LEFT JOIN org_employee_department a ON a.employee_id=e.id AND a.department_id=m.department_id
                WHERE e.id=? AND (e.employment_status<>'ACTIVE' OR a.employee_id IS NULL)
                """).param(employee).update();
    }
}
