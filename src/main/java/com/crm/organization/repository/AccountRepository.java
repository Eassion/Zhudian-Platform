package com.crm.organization.repository;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.crm.organization.entity.AccountEntity;
import com.crm.organization.entity.EmployeeEntity;
import com.crm.organization.mapper.AccountMapper;
import com.crm.organization.mapper.EmployeeMapper;
import com.crm.organization.model.EmployeeModels.Account;
import com.crm.organization.model.EmployeeModels.AccountStatus;
import com.crm.organization.model.EmployeeModels.EmploymentStatus;
import com.github.yulichang.wrapper.MPJLambdaWrapper;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public class AccountRepository {
    private final AccountMapper accounts;
    private final EmployeeMapper employees;

    AccountRepository(AccountMapper accounts, EmployeeMapper employees) {
        this.accounts = accounts;
        this.employees = employees;
    }

    public Optional<String> findActivePasswordHash(String loginName) {
        var query = new MPJLambdaWrapper<>(AccountEntity.class)
                .select(AccountEntity::getPasswordHash)
                .innerJoin(EmployeeEntity.class, EmployeeEntity::getAccountId, AccountEntity::getId)
                .eq(AccountEntity::getLoginName, loginName)
                .eq(AccountEntity::getStatus, AccountStatus.ACTIVE)
                .eq(EmployeeEntity::getEmploymentStatus, EmploymentStatus.ACTIVE)
                .isNotNull(AccountEntity::getPasswordHash);
        return Optional.ofNullable(accounts.selectJoinOne(AccountEntity.class, query)).map(AccountEntity::getPasswordHash);
    }

    public Optional<Long> findActiveEmployeeId(String loginName) {
        var query = new MPJLambdaWrapper<>(EmployeeEntity.class)
                .select(EmployeeEntity::getId)
                .innerJoin(AccountEntity.class, AccountEntity::getId, EmployeeEntity::getAccountId)
                .eq(AccountEntity::getLoginName, loginName)
                .eq(AccountEntity::getStatus, AccountStatus.ACTIVE)
                .eq(EmployeeEntity::getEmploymentStatus, EmploymentStatus.ACTIVE);
        return Optional.ofNullable(employees.selectJoinOne(EmployeeEntity.class, query)).map(EmployeeEntity::getId);
    }

    public Optional<Account> findForEmployee(long employeeId) {
        var query = new MPJLambdaWrapper<>(AccountEntity.class)
                .select(AccountEntity::getId, AccountEntity::getLoginName, AccountEntity::getStatus)
                .innerJoin(EmployeeEntity.class, EmployeeEntity::getAccountId, AccountEntity::getId)
                .eq(EmployeeEntity::getId, employeeId);
        return Optional.ofNullable(accounts.selectJoinOne(AccountEntity.class, query)).map(AccountEntity::toModel);
    }

    public boolean hasPassword(long accountId) {
        return accounts.exists(Wrappers.lambdaQuery(AccountEntity.class)
                .eq(AccountEntity::getId, accountId).isNotNull(AccountEntity::getPasswordHash));
    }

    public long insert(String username, String hash, AccountStatus status) {
        var account = new AccountEntity(username, hash, status);
        accounts.insert(account);
        return account.getId();
    }

    public void update(long accountId, String username, String hash, AccountStatus status) {
        accounts.update(Wrappers.lambdaUpdate(AccountEntity.class)
                .set(AccountEntity::getLoginName, username)
                .set(AccountEntity::getStatus, status)
                .set(hash != null, AccountEntity::getPasswordHash, hash)
                .eq(AccountEntity::getId, accountId));
    }

    public void linkToEmployee(long accountId, long employeeId) {
        employees.update(Wrappers.lambdaUpdate(EmployeeEntity.class)
                .set(EmployeeEntity::getAccountId, accountId).eq(EmployeeEntity::getId, employeeId));
    }
}
