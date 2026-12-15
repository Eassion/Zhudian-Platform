package com.crm.organization.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.crm.organization.model.Department;

import java.time.LocalDateTime;

@TableName("org_department")
public class DepartmentEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long parentId;
    private String code;
    private String name;
    private String description;
    private boolean enabled;
    private int sortOrder;

    private String deptType;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private Long createdBy;
    private Long updatedBy;

    protected DepartmentEntity() {}

    public DepartmentEntity(Department input, long actor) {
        createdBy = actor;
        updatedBy = actor;
        deptType = input.deptType();
        parentId = input.parentId();
        code = input.code();
        name = input.name();
        description = input.description();
        enabled = input.enabled();
        sortOrder = input.sortOrder();
    }

    public String getDeptType() {
        return deptType;
    }

    public Long getUpdatedBy() {
        return updatedBy;
    }

    public Long getId() {
        return id;
    }

    public Long getParentId() {
        return parentId;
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

    public boolean getEnabled() {
        return enabled;
    }

    public int getSortOrder() {
        return sortOrder;
    }

    public Department toModel() {
        return new Department(id, parentId, code, name, description, enabled, sortOrder,
                deptType == null ? "DEPARTMENT" : deptType, createdBy, updatedBy, createdAt, updatedAt);
    }
}
