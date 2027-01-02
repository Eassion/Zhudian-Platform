package com.crm.organization.service;

import com.crm.common.security.PasswordPolicy;
import com.crm.organization.model.EmployeeModels.AccountStatus;
import com.crm.organization.repository.AccountRepository;
import com.crm.organization.repository.RoleRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.Base64;

@Component
class AdministratorBootstrap implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(AdministratorBootstrap.class);
    private final OrganizationWrites writes;
    private final RoleRepository roles;
    private final AccountRepository accounts;
    private final JdbcClient jdbc;
    private final PasswordEncoder encoder;
    private final Environment environment;

    AdministratorBootstrap(OrganizationWrites writes, RoleRepository roles, AccountRepository accounts,
                           JdbcClient jdbc, PasswordEncoder encoder, Environment environment) {
        this.writes = writes;
        this.roles = roles;
        this.accounts = accounts;
        this.jdbc = jdbc;
        this.encoder = encoder;
        this.environment = environment;
    }

    @Override
    public void run(ApplicationArguments args) {
        Path file = writes.run(this::initialize);
        if (file != null) {
            log.info("已创建超级管理员 admin，初始密码文件为 {}，请改密后删除", file);
        }
    }

    private Path initialize() {
        long groupId = roles.lockAdministratorGroup();
        // 仅初始化新库。已有账号更名、禁用或撤权后，启动时不能恢复其权限。
        if (jdbc.sql("SELECT EXISTS(SELECT 1 FROM iam_account) OR EXISTS(SELECT 1 FROM org_employee)")
                .query(Boolean.class).single()) {
            return null;
        }

        String configured = environment.getProperty("CRM_INITIAL_ADMIN_PASSWORD");
        String password = configured == null ? generatePassword() : configured;
        if (!PasswordPolicy.isValid(password)) {
            throw new IllegalStateException("CRM_INITIAL_ADMIN_PASSWORD " + PasswordPolicy.REQUIREMENTS);
        }
        long accountId = accounts.insert("admin", encoder.encode(password), AccountStatus.ACTIVE);
        jdbc.sql("""
                INSERT INTO org_employee (account_id, employee_no, name, employment_status, identity_kind)
                VALUES (?, 'EMP00001', '系统管理员', 'ACTIVE', 'BOOTSTRAP')
                """).param(accountId).update();
        long employeeId = jdbc.sql("SELECT id FROM org_employee WHERE account_id = ?")
                .param(accountId).query(Long.class).single();
        jdbc.sql("INSERT INTO iam_group_member(group_id,employee_id) VALUES(?,?)").params(groupId,employeeId).update();
        return configured == null ? saveInitialPassword(password) : null;
    }

    private static String generatePassword() {
        byte[] bytes = new byte[24];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static Path saveInitialPassword(String password) {
        try {
            Path directory = Path.of(System.getProperty("user.home"), ".crm");
            Files.createDirectories(directory,
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            Path file = Files.createTempFile(directory, "initial-admin-", ".txt",
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            return Files.writeString(file, password + System.lineSeparator(),
                    StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
        } catch (IOException | UnsupportedOperationException ex) {
            throw new IllegalStateException("无法安全保存初始密码，请通过 CRM_INITIAL_ADMIN_PASSWORD 指定", ex);
        }
    }
}
