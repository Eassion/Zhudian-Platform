package com.crm.organization.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.crm.organization.model.EmployeeModels.Membership;

@TableName("org_employee_department")
public class EmployeeDepartmentEntity {
    private Long employeeId;
    private Long departmentId;
    @TableField("is_primary")
    private boolean primary;
    @TableField(exist = false)
    private String departmentName;

    protected EmployeeDepartmentEntity() {}

    public EmployeeDepartmentEntity(long employeeId, long departmentId, boolean primary) {
        this.employeeId = employeeId;
        this.departmentId = departmentId;
        this.primary = primary;
    }

    public Long getEmployeeId() {
        return employeeId;
    }

    public Long getDepartmentId() {
        return departmentId;
    }

    public boolean getPrimary() {
        return primary;
    }

    public String getDepartmentName() {
        return departmentName;
    }

    public Membership toModel() {
        return new Membership(departmentId, departmentName, primary);
    }
}
