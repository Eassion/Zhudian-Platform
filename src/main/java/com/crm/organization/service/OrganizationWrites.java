package com.crm.organization.service;

import com.crm.common.exception.ApiErrors;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

@Component
public class OrganizationWrites {
    private final ReentrantLock writeLock = new ReentrantLock(true);
    private final TransactionTemplate transaction;

    OrganizationWrites(PlatformTransactionManager manager) {
        this.transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public <T> T run(Supplier<T> action) {
        try {
            if (!writeLock.tryLock(5, TimeUnit.SECONDS)) {
                throw ApiErrors.conflict("组织架构正在修改，请稍后重试");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw ApiErrors.conflict("组织架构写入已中断，请稍后重试");
        }

        try {
            return transaction.execute(status -> action.get());
        } finally {
            writeLock.unlock();
        }
    }
}
