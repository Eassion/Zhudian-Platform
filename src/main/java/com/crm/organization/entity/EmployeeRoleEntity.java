package com.crm.organization.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.crm.organization.model.RoleModels.Grant;
import com.crm.organization.model.RoleModels.ScopeType;
import java.time.LocalDateTime;

@TableName("iam_employee_role")
public class EmployeeRoleEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long employeeId;
    private Long roleId;
    private ScopeType scopeType;
    private Long departmentId;
    private LocalDateTime grantedAt;
    private Long grantedBy;
    @TableField(exist = false)
    private String roleName;

    protected EmployeeRoleEntity() {}

    public EmployeeRoleEntity(long employeeId, long roleId, ScopeType scopeType,
                              Long departmentId, Long grantedBy) {
        this.employeeId = employeeId;
        this.roleId = roleId;
        this.scopeType = scopeType;
        this.departmentId = departmentId;
        this.grantedBy = grantedBy;
    }

    public Long getId() {
        return id;
    }

    public Long getEmployeeId() {
        return employeeId;
    }

    public Long getRoleId() {
        return roleId;
    }

    public ScopeType getScopeType() {
        return scopeType;
    }

    public Long getDepartmentId() {
        return departmentId;
    }

    public LocalDateTime getGrantedAt() {
        return grantedAt;
    }

    public Long getGrantedBy() {
        return grantedBy;
    }

    public String getRoleName() {
        return roleName;
    }

    public Grant toModel() {
        return new Grant(id, employeeId, roleId, roleName, scopeType, departmentId, grantedAt, grantedBy);
    }
}
