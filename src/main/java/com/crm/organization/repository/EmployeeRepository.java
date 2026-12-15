package com.crm.organization.repository;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.crm.common.web.Page;
import com.crm.organization.entity.DepartmentEntity;
import com.crm.organization.entity.EmployeeDepartmentEntity;
import com.crm.organization.entity.EmployeeEntity;
import com.crm.organization.entity.EmployeeFeishuAccountEntity;
import com.crm.organization.mapper.EmployeeDepartmentMapper;
import com.crm.organization.mapper.EmployeeFeishuAccountMapper;
import com.crm.organization.mapper.EmployeeMapper;
import com.crm.organization.model.DepartmentScope;
import com.crm.organization.model.EmployeeModels.Employee;
import com.crm.organization.model.EmployeeModels.EmploymentStatus;
import com.crm.organization.model.EmployeeModels.FeishuAccount;
import com.crm.organization.model.EmployeeModels.Membership;
import com.github.yulichang.wrapper.MPJLambdaWrapper;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public class EmployeeRepository {
    private final EmployeeMapper employees;
    private final EmployeeDepartmentMapper memberships;
    private final EmployeeFeishuAccountMapper feishuAccounts;

    EmployeeRepository(EmployeeMapper employees, EmployeeDepartmentMapper memberships,
                       EmployeeFeishuAccountMapper feishuAccounts) {
        this.employees = employees;
        this.memberships = memberships;
        this.feishuAccounts = feishuAccounts;
    }

    public Page<Employee> search(String keyword, Long departmentId, EmploymentStatus status,
                                 DepartmentScope scope, int page, int size) {
        var query = visibleEmployees(scope);
        if (departmentId != null) {
            query.innerJoin(EmployeeDepartmentEntity.class, "requested",
                            EmployeeDepartmentEntity::getEmployeeId, EmployeeEntity::getId)
                    .eq("requested", EmployeeDepartmentEntity::getDepartmentId, departmentId);
        }
        if (keyword != null && !keyword.isBlank()) {
            String pattern = keyword.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
            query.and(match -> match.like(EmployeeEntity::getName, pattern).or()
                    .like(EmployeeEntity::getEmployeeNo, pattern));
        }
        query.eq(status != null, EmployeeEntity::getEmploymentStatus, status).orderByAsc(EmployeeEntity::getId);
        var result = employees.selectJoinPage(
                new com.baomidou.mybatisplus.extension.plugins.pagination.Page<EmployeeEntity>((long) page + 1, size),
                EmployeeEntity.class, query);
        return new Page<>(result.getRecords().stream().map(EmployeeEntity::toModel).toList(),
                result.getTotal(), page, size);
    }

    public Optional<Employee> findById(long id) {
        return Optional.ofNullable(employees.selectById(id)).map(EmployeeEntity::toModel);
    }

    public Optional<Employee> findVisibleById(long id, DepartmentScope scope) {
        if (scope.company()) {
            return findById(id);
        }
        var query = visibleEmployees(scope).eq(EmployeeEntity::getId, id);
        return Optional.ofNullable(employees.selectJoinOne(EmployeeEntity.class, query)).map(EmployeeEntity::toModel);
    }

    public boolean lockById(long id) {
        return employees.selectOne(Wrappers.lambdaQuery(EmployeeEntity.class)
                .select(EmployeeEntity::getId)
                .eq(EmployeeEntity::getId, id)
                .last("FOR UPDATE")) != null;
    }

    public Optional<FeishuAccount> findFeishuAccount(long employeeId) {
        return Optional.ofNullable(feishuAccounts.selectById(employeeId)).map(EmployeeFeishuAccountEntity::toModel);
    }

    public FeishuAccount saveFeishuAccount(long employeeId, String tenantKey, String userId) {
        var row = new EmployeeFeishuAccountEntity(employeeId, tenantKey, userId);
        if (feishuAccounts.selectById(employeeId) == null) {
            feishuAccounts.insert(row);
        } else {
            feishuAccounts.updateById(row);
        }
        return feishuAccounts.selectById(employeeId).toModel();
    }

    public void deleteFeishuAccount(long employeeId) {
        feishuAccounts.deleteById(employeeId);
    }

    public long insert(Employee employee, long actor) {
        var row = new EmployeeEntity(employee, actor);
        employees.insert(row);
        return row.getId();
    }

    public void update(Employee employee, long actor) {
        employees.update(Wrappers.lambdaUpdate(EmployeeEntity.class)
                .set(EmployeeEntity::getUpdatedBy, actor)
                .set(EmployeeEntity::getEmployeeNo, employee.employeeNo())
                .set(EmployeeEntity::getName, employee.name())
                .set(EmployeeEntity::getManagerId, employee.managerId())
                .set(EmployeeEntity::getJobTitle, employee.jobTitle())
                .set(EmployeeEntity::getEmploymentStatus, employee.employmentStatus())
                .set(EmployeeEntity::getEntryDate, employee.entryDate())
                // 隐藏号码的查询结果为 null，回传空值时保留原号码。
                .set(employee.phone() != null && !employee.phone().isBlank(), EmployeeEntity::getPhone, employee.phone())
                .setSql(employee.phone() == null || employee.phone().isBlank(), "phone = IF(phone_status, phone, NULL)")
                .set(EmployeeEntity::getEmail, employee.email())
                .eq(EmployeeEntity::getId, employee.id()));
    }

    public List<Membership> findMemberships(long id) {
        var query = new MPJLambdaWrapper<>(EmployeeDepartmentEntity.class)
                .select(EmployeeDepartmentEntity::getDepartmentId, EmployeeDepartmentEntity::getPrimary)
                .selectAs(DepartmentEntity::getName, EmployeeDepartmentEntity::getDepartmentName)
                .innerJoin(DepartmentEntity.class, DepartmentEntity::getId, EmployeeDepartmentEntity::getDepartmentId)
                .eq(EmployeeDepartmentEntity::getEmployeeId, id)
                .orderByDesc(EmployeeDepartmentEntity::getPrimary)
                .orderByAsc(DepartmentEntity::getSortOrder, DepartmentEntity::getId);
        return memberships.selectJoinList(EmployeeDepartmentEntity.class, query).stream()
                .map(EmployeeDepartmentEntity::toModel).toList();
    }

    public void addMembership(long employeeId, long departmentId, boolean primary) {
        memberships.insert(new EmployeeDepartmentEntity(employeeId, departmentId, primary));
    }

    public void removeMembership(long employeeId, long departmentId) {
        memberships.delete(Wrappers.lambdaQuery(EmployeeDepartmentEntity.class)
                .eq(EmployeeDepartmentEntity::getEmployeeId, employeeId)
                .eq(EmployeeDepartmentEntity::getDepartmentId, departmentId));
    }

    public void setPrimary(long employeeId, long departmentId, boolean primary) {
        memberships.update(Wrappers.lambdaUpdate(EmployeeDepartmentEntity.class)
                .set(EmployeeDepartmentEntity::getPrimary, primary)
                .eq(EmployeeDepartmentEntity::getEmployeeId, employeeId)
                .eq(EmployeeDepartmentEntity::getDepartmentId, departmentId));
    }

    private MPJLambdaWrapper<EmployeeEntity> visibleEmployees(DepartmentScope scope) {
        var query = new MPJLambdaWrapper<>(EmployeeEntity.class).selectAll();
        if (!scope.company()) {
            query.distinct()
                    .innerJoin(EmployeeDepartmentEntity.class, "visible",
                            EmployeeDepartmentEntity::getEmployeeId, EmployeeEntity::getId)
                    .in("visible", EmployeeDepartmentEntity::getDepartmentId, scope.departmentIds());
        }
        return query;
    }
}
