package com.crm.organization.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.crm.organization.model.RoleModels.Role;
import com.crm.organization.model.RoleModels.RoleType;

import java.time.LocalDateTime;

@TableName("iam_role")
public class RoleEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String code;
    private String name;
    private String description;
    @TableField("is_builtin")
    private boolean builtin;
    private boolean enabled;
    private Long departmentId;

    @TableField("is_sys")
    private boolean systemPreset;
    private Integer roleType;
    @TableField("business_name")
    private String businessCode;
    @TableField(exist = false)
    private String businessLabel;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private Long version;
    private Long createdBy;
    private Long updatedBy;

    protected RoleEntity() {}

    public RoleEntity(String code, String name, String description, RoleType type,
                      String businessCode, boolean enabled, long actor) {
        createdBy = actor;
        updatedBy = actor;
        this.code = code;
        this.name = name;
        this.description = description;
        this.roleType = type.value();
        this.businessCode = businessCode;
        this.enabled = enabled;
    }

    public Long getVersion() {
        return version;
    }

    public boolean getSystemPreset() {
        return systemPreset;
    }

    public Long getUpdatedBy() {
        return updatedBy;
    }

    public Long getId() {
        return id;
    }

    public Long getDepartmentId() {
        return departmentId;
    }

    public String getCode() {
        return code;
    }

    public String getName() {
        return name;
    }

    public String getDescription() {
        return description;
    }

    public boolean getBuiltin() {
        return builtin;
    }

    public boolean getEnabled() {
        return enabled;
    }

    public Role toModel() {
        RoleType type = RoleType.fromDatabase(roleType);
        return new Role(id, code, name, description, builtin, enabled, type,
                type == RoleType.BUSINESS ? businessCode : null,
                type == RoleType.BUSINESS ? businessLabel : null, systemPreset,
                createdBy, updatedBy, createdAt, updatedAt, version.toString());
    }
}
