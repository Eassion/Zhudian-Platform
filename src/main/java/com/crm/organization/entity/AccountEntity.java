package com.crm.organization.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.crm.organization.model.EmployeeModels.Account;
import com.crm.organization.model.EmployeeModels.AccountStatus;

import java.time.LocalDateTime;
import java.time.ZoneOffset;

@TableName("iam_account")
public class AccountEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String loginName;
    private String passwordHash;
    private AccountStatus status;
    private LocalDateTime activatedAt;
    @TableField(insertStrategy = FieldStrategy.NEVER,
            updateStrategy = FieldStrategy.NEVER)
    private Boolean activated;

    public Boolean getActivated() { return activated; }

    protected AccountEntity() {}

    public AccountEntity(String loginName, String passwordHash, AccountStatus status) {
        this.loginName = loginName;
        this.passwordHash = passwordHash;
        // 只有初始化系统管理员直接启用。员工初始密码需本人首次改密。
        if (status == AccountStatus.ACTIVE && passwordHash != null) activatedAt = LocalDateTime.now(ZoneOffset.UTC);
        this.status = status;
    }

    public Long getId() {
        return id;
    }

    public String getLoginName() {
        return loginName;
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    public AccountStatus getStatus() {
        return status;
    }

    public Account toModel() {
        return new Account(id, loginName, status);
    }
}
