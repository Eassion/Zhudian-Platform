package com.crm.organization.entity;

import com.baomidou.mybatisplus.annotation.TableName;

@TableName("iam_role_permission")
public class RolePermissionEntity {
    private Long roleId;
    private String permissionCode;

    protected RolePermissionEntity() {}

    public RolePermissionEntity(long roleId, String permissionCode) {
        this.roleId = roleId;
        this.permissionCode = permissionCode;
    }

    public Long getRoleId() {
        return roleId;
    }

    public String getPermissionCode() {
        return permissionCode;
    }
}
