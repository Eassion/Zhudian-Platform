package com.crm.organization.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.crm.organization.model.EmployeeModels.FeishuAccount;

import java.time.LocalDateTime;

@TableName("org_employee_feishu_account")
public class EmployeeFeishuAccountEntity {
    @TableId(type = IdType.INPUT)
    private Long employeeId;
    private String tenantKey;
    private String userId;
    private LocalDateTime boundAt;

    protected EmployeeFeishuAccountEntity() {}

    public EmployeeFeishuAccountEntity(long employeeId, String tenantKey, String userId) {
        this.employeeId = employeeId;
        this.tenantKey = tenantKey;
        this.userId = userId;
    }

    public FeishuAccount toModel() {
        return new FeishuAccount(employeeId, tenantKey, userId, boundAt);
    }
}
