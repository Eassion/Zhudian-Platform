package com.crm.organization.entity;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.crm.organization.model.RoleModels.Permission;

@TableName("iam_permission")
public class PermissionEntity {
    @TableId
    private String code;
    private String name;
    private boolean supportsDepartmentScope;

    protected PermissionEntity() {}

    public String getCode() {
        return code;
    }

    public String getName() {
        return name;
    }

    public boolean getSupportsDepartmentScope() {
        return supportsDepartmentScope;
    }

    public Permission toModel() {
        return new Permission(code, name, supportsDepartmentScope);
    }
}
