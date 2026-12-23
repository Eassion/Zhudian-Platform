-- 从旧版组织库升级。保留原账号、员工、权限 ID 和授权关系。
ALTER TABLE iam_account
    DROP CHECK iam_account_chk_2,
    ADD COLUMN login_method VARCHAR(16) NOT NULL DEFAULT 'ACCOUNT' AFTER login_type,
    ADD COLUMN login_phone VARCHAR(16) AFTER login_method,
    ADD COLUMN activated_at DATETIME(6) AFTER login_phone,
    ADD COLUMN activated BOOLEAN GENERATED ALWAYS AS (activated_at IS NOT NULL) VIRTUAL AFTER activated_at,
    ADD COLUMN last_login_at DATETIME(6) AFTER activated,
    ADD COLUMN frozen_at DATETIME(6) AFTER last_login_at,
    ADD COLUMN frozen_reason VARCHAR(500) AFTER frozen_at,
    ADD UNIQUE KEY uq_login_phone (login_phone),
    ADD CONSTRAINT chk_login_method CHECK (login_method IN ('ACCOUNT', 'EMAIL', 'PHONE')),
    ADD CONSTRAINT chk_login_type CHECK (login_type IN ('ACCOUNT', 'EMAIL', 'PHONE'));

-- 旧库没有激活时间，以账号最后更新时间近似，避免已激活账号无法登录。
UPDATE iam_account SET activated_at = updated_at, updated_at = updated_at
WHERE status IN ('ACTIVE', 'FROZEN', 'DISABLED') AND password_hash IS NOT NULL;

ALTER TABLE org_employee
    ADD COLUMN resignation_date DATETIME(6) AFTER employment_status,
    ADD COLUMN resignation_reason VARCHAR(500) AFTER resignation_date;

CREATE TABLE org_employee_sequence (
    prefix VARCHAR(16) PRIMARY KEY,
    next_value BIGINT NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

INSERT INTO org_employee_sequence (prefix, next_value)
SELECT 'ZD', COALESCE(MAX(CAST(SUBSTRING(employee_no, 3) AS UNSIGNED)), 0) + 1
FROM org_employee WHERE employee_no REGEXP '^ZD[0-9]{6,18}$';

CREATE TABLE sys_config (
    id            BIGINT       NOT NULL AUTO_INCREMENT,
    category      VARCHAR(64)  NOT NULL COMMENT '参数分组',
    config_name   VARCHAR(128) NOT NULL COMMENT '参数名称',
    config_key    VARCHAR(128) NOT NULL COMMENT '参数唯一标识',
    config_value  JSON         NOT NULL COMMENT '参数值',
    config_type   VARCHAR(16)  NOT NULL DEFAULT 'SYSTEM' COMMENT '参数类型',
    visible       BOOLEAN      NOT NULL DEFAULT FALSE COMMENT '是否允许前端按键读取',
    description   VARCHAR(500) COMMENT '参数说明',
    version       BIGINT       NOT NULL DEFAULT 1 COMMENT '版本号',
    created_by    BIGINT       COMMENT '创建人',
    created_at    DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_by    BIGINT       COMMENT '最后修改人',
    updated_at    DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uq_sys_config_key (config_key),
    KEY idx_sys_config_category (category),
    FOREIGN KEY (created_by) REFERENCES org_employee (id),
    FOREIGN KEY (updated_by) REFERENCES org_employee (id),
    CHECK (TRIM(category) <> ''),
    CHECK (TRIM(config_name) <> ''),
    CHECK (TRIM(config_key) <> ''),
    CHECK (config_type IN ('SYSTEM', 'CUSTOM')),
    CHECK (visible IN (FALSE, TRUE)),
    CHECK (config_key <> 'security.default_password' OR visible = FALSE),
    CHECK (version >= 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin COMMENT='系统参数配置表';

INSERT INTO sys_config (category, config_name, config_key, config_value, config_type, visible, description)
VALUES
    ('security', '页面水印设置', 'security.page_watermark', '{"enabled":false,"size":"SMALL"}',
     'SYSTEM', FALSE, '控制工作台页面水印的显示状态和尺寸'),
    ('security', '新员工默认密码', 'security.default_password', 'null',
     'SYSTEM', FALSE, '直接开通员工账号时使用的初始密码，首次登录必须修改');

DELIMITER //

CREATE TRIGGER sys_config_protect_delete
BEFORE DELETE ON sys_config FOR EACH ROW
BEGIN
    IF OLD.config_type = 'SYSTEM' THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Cannot delete a system parameter';
    END IF;
END//

CREATE TRIGGER sys_config_protect_update
BEFORE UPDATE ON sys_config FOR EACH ROW
BEGIN
    IF OLD.config_type = 'SYSTEM' AND (NEW.config_type <> OLD.config_type OR NEW.config_key <> OLD.config_key) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Cannot change a system parameter key or type';
    END IF;
END//

DELIMITER ;

INSERT INTO iam_permission (code, name, supports_department_scope) VALUES
    ('org.account.read', '查看员工账号', FALSE),
    ('org.account.manage', '维护员工账号', FALSE),
    ('org.employee.finance.read', '查看员工财务资料', FALSE),
    ('org.employee.finance.manage', '维护员工银行资料', FALSE);
