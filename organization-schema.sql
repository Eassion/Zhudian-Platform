-- CRM 单企业组织架构
-- MySQL 8.4。请在已选中的空数据库执行此初始化脚本。
-- 表统一使用 InnoDB 和 utf8mb4，名称及编号的比较区分大小写。
-- iam_account 保存登录身份、密码哈希及账号状态。
-- DATETIME(6) 按 UTC 保存，应用的 MySQL 连接会话统一使用 +00:00。

-- 初始化文件按 UTF-8 保存，显式设置导入会话的字符集。
SET NAMES utf8mb4;
SET time_zone = '+00:00';

CREATE TABLE iam_account (
    id          BIGINT       NOT NULL AUTO_INCREMENT,
    login_name  VARCHAR(128) NOT NULL,
    password_hash VARCHAR(255),
    status      VARCHAR(16)  NOT NULL DEFAULT 'PENDING',
    is_freeze   BOOLEAN GENERATED ALWAYS AS (status = 'FROZEN') VIRTUAL,
    active      BOOLEAN GENERATED ALWAYS AS (status = 'ACTIVE') VIRTUAL,
    login_type  VARCHAR(16)  COMMENT '最近一次成功登录方式',
    login_method VARCHAR(16) NOT NULL DEFAULT 'ACCOUNT',
    login_phone VARCHAR(16),
    activated_at DATETIME(6),
    activated BOOLEAN GENERATED ALWAYS AS (activated_at IS NOT NULL) VIRTUAL,
    last_login_at DATETIME(6),
    frozen_at DATETIME(6),
    frozen_reason VARCHAR(500),
    client_id   VARCHAR(255) COMMENT '最近一次成功登录的终端 ID',
    created_at  DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at  DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uq_iam_account_login_name (login_name),
    CHECK (TRIM(login_name) <> ''),
    UNIQUE KEY uq_login_phone (login_phone),
    CHECK (login_method IN ('ACCOUNT', 'EMAIL', 'PHONE')),
    CHECK (login_type IN ('ACCOUNT', 'EMAIL', 'PHONE')),
    CHECK (status IN ('PENDING', 'ACTIVE', 'FROZEN', 'DISABLED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE org_employee_sequence (
    prefix VARCHAR(16) PRIMARY KEY,
    next_value BIGINT NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

INSERT INTO org_employee_sequence VALUES ('ZD', 1);

CREATE TABLE iam_session (
    id          BIGINT      NOT NULL AUTO_INCREMENT,
    account_id  BIGINT      NOT NULL,
    expires_at  DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    KEY idx_iam_session_expiration (expires_at),
    FOREIGN KEY (account_id) REFERENCES iam_account (id)
) ENGINE=InnoDB;

CREATE TABLE iam_session_token (
    refresh_hash      BINARY(32)  NOT NULL,
    access_hash       BINARY(32)  NOT NULL,
    session_id        BIGINT      NOT NULL,
    access_expires_at DATETIME(6) NOT NULL,
    refresh_used      BOOLEAN     NOT NULL DEFAULT FALSE,
    PRIMARY KEY (refresh_hash),
    UNIQUE KEY uq_iam_session_access_hash (access_hash),
    FOREIGN KEY (session_id) REFERENCES iam_session (id) ON DELETE CASCADE
) ENGINE=InnoDB;

-- 先建员工表，以便部门、角色和审计字段引用员工。
CREATE TABLE org_employee (
    id                BIGINT       NOT NULL AUTO_INCREMENT,
    account_id        BIGINT,
    employee_no       VARCHAR(64)  NOT NULL,
    name              VARCHAR(128) NOT NULL,
    pinyin            VARCHAR(512),
    sex               VARCHAR(32)  COMMENT '性别选项编码',
    birthday          DATE,
    avatar            VARCHAR(2048) COMMENT '头像文件地址',
    signature         VARCHAR(2048) COMMENT '签名图片地址',
    description       LONGTEXT     COMMENT '个人介绍',
    manager_id        BIGINT,
    job_title         VARCHAR(128),
    level_code        VARCHAR(64)  COMMENT '组织层级选项编码',
    employment_status VARCHAR(16)  NOT NULL DEFAULT 'PENDING',
    resignation_date DATETIME(6),
    resignation_reason VARCHAR(500),
    entry_date        DATE,
    phone             VARCHAR(32),
    phone_status      BOOLEAN      NOT NULL DEFAULT FALSE COMMENT '是否隐藏手机号',
    email             VARCHAR(254) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_ci,
    user_area         VARCHAR(128),
    user_language     VARCHAR(64),
    user_time_zone    VARCHAR(64),
    biz_type          VARCHAR(64),
    is_hecom_staff    BOOLEAN      NOT NULL DEFAULT FALSE COMMENT '是否红圈员工',
    is_outer          BOOLEAN      NOT NULL DEFAULT FALSE COMMENT '是否为外部协作',
    outer_name        VARCHAR(128),
    created_by        BIGINT,
    updated_by        BIGINT,
    created_at        DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at        DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uq_org_employee_account (account_id),
    UNIQUE KEY uq_org_employee_no (employee_no),
    UNIQUE KEY uq_org_employee_email (email),
    KEY idx_org_employee_manager (manager_id),
    FOREIGN KEY (account_id) REFERENCES iam_account (id),
    FOREIGN KEY (manager_id) REFERENCES org_employee (id),
    FOREIGN KEY (created_by) REFERENCES org_employee (id),
    FOREIGN KEY (updated_by) REFERENCES org_employee (id),
    CHECK (TRIM(employee_no) <> ''),
    CHECK (TRIM(name) <> ''),
    CHECK (phone_status IN (FALSE, TRUE)),
    CHECK (is_hecom_staff IN (FALSE, TRUE)),
    CHECK (is_outer IN (FALSE, TRUE)),
    CHECK (employment_status IN ('PENDING', 'ACTIVE', 'LEFT'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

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

-- 可在导入前通过同一连接设置 @crm_default_password。未设置时保留 JSON null，禁止直接开户。
INSERT INTO sys_config (category, config_name, config_key, config_value, config_type, visible, description)
VALUES
    ('security', '页面水印设置', 'security.page_watermark', '{"enabled":false,"size":"SMALL"}',
     'SYSTEM', FALSE, '控制工作台页面水印的显示状态和尺寸'),
    ('security', '新员工默认密码', 'security.default_password', COALESCE(JSON_QUOTE(@crm_default_password), 'null'),
     'SYSTEM', FALSE, '直接开通员工账号时使用的初始密码，首次登录必须修改');
SET @crm_default_password = NULL;

-- 财务资料按员工一对一保存，普通员工查询无需读取银行信息。
CREATE TABLE org_employee_finance (
    employee_id                   BIGINT NOT NULL,
    bank_account                  VARCHAR(128) COMMENT '银行账号，保留前导零',
    bank                          VARCHAR(255) COMMENT '开户行',
    loan_amount                   DECIMAL(19,2) NOT NULL DEFAULT 0 COMMENT '累计备用金借款',
    refund_amount                 DECIMAL(19,2) NOT NULL DEFAULT 0 COMMENT '累计备用金退还',
    accumulative_deduction_amount DECIMAL(19,2) NOT NULL DEFAULT 0 COMMENT '累计报销抵扣',
    balance                       DECIMAL(21,2) GENERATED ALWAYS AS
        (loan_amount - refund_amount - accumulative_deduction_amount) STORED,
    PRIMARY KEY (employee_id),
    FOREIGN KEY (employee_id) REFERENCES org_employee (id),
    CHECK (loan_amount >= 0 AND refund_amount >= 0 AND accumulative_deduction_amount >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE org_employee_follow_up (
    employee_id BIGINT NOT NULL,
    follower_id BIGINT NOT NULL,
    PRIMARY KEY (employee_id, follower_id),
    FOREIGN KEY (employee_id) REFERENCES org_employee (id) ON DELETE CASCADE,
    FOREIGN KEY (follower_id) REFERENCES org_employee (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE org_department (
    id          BIGINT       NOT NULL AUTO_INCREMENT,
    parent_id   BIGINT,
    code        VARCHAR(64)  NOT NULL,
    name        VARCHAR(128) NOT NULL,
    description TEXT,
    dept_type   VARCHAR(64)  COMMENT '组织类型',
    biz_type    VARCHAR(64),
    owner_id    BIGINT       COMMENT '部门所有人（员工 ID）',
    is_outer    BOOLEAN      NOT NULL DEFAULT FALSE,
    outer_name  VARCHAR(128),
    im_group_id VARCHAR(255),
    im_group_enabled BOOLEAN NOT NULL DEFAULT FALSE,
    enabled     BOOLEAN      NOT NULL DEFAULT TRUE,
    sort_order  INT          NOT NULL DEFAULT 0,
    created_by  BIGINT,
    updated_by  BIGINT,
    created_at  DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at  DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uq_org_department_code (code),
    UNIQUE KEY uq_org_department_sibling_name (parent_id, name),
    -- 顶层部门的 parent_id 为空，需要单独去重。
    UNIQUE KEY uq_org_department_root_name ((CASE WHEN parent_id IS NULL THEN name END)),
    KEY idx_org_department_tree (parent_id, sort_order, id),
    FOREIGN KEY (parent_id) REFERENCES org_department (id),
    FOREIGN KEY (owner_id) REFERENCES org_employee (id),
    FOREIGN KEY (created_by) REFERENCES org_employee (id),
    FOREIGN KEY (updated_by) REFERENCES org_employee (id),
    CHECK (is_outer IN (FALSE, TRUE)),
    CHECK (im_group_enabled IN (FALSE, TRUE)),
    CHECK (TRIM(code) <> ''),
    CHECK (TRIM(name) <> ''),
    CHECK (enabled IN (FALSE, TRUE))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

-- 节点级别由完整部门树推导，移动部门后子树的级别随之改变。
CREATE SQL SECURITY INVOKER VIEW org_department_hierarchy AS
WITH RECURSIVE tree (id, parent_id, org_level) AS (
    SELECT id, parent_id, 1 FROM org_department WHERE parent_id IS NULL
    UNION ALL
    SELECT d.id, d.parent_id, t.org_level + 1
    FROM org_department d JOIN tree t ON d.parent_id = t.id
)
SELECT id, parent_id, org_level FROM tree;

-- 主管、跟进人均可多选，不隐含任职或权限授予。
CREATE TABLE org_department_manager (
    department_id BIGINT NOT NULL,
    employee_id   BIGINT NOT NULL,
    PRIMARY KEY (department_id, employee_id),
    FOREIGN KEY (department_id) REFERENCES org_department (id) ON DELETE CASCADE,
    FOREIGN KEY (employee_id) REFERENCES org_employee (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE org_department_follow_up (
    department_id BIGINT NOT NULL,
    follower_id   BIGINT NOT NULL,
    PRIMARY KEY (department_id, follower_id),
    FOREIGN KEY (department_id) REFERENCES org_department (id) ON DELETE CASCADE,
    FOREIGN KEY (follower_id) REFERENCES org_employee (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE org_employee_feishu_account (
    employee_id BIGINT       NOT NULL,
    tenant_key  VARCHAR(128) NOT NULL,
    user_id     VARCHAR(128) NOT NULL,
    bound_at    DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (employee_id),
    UNIQUE KEY uq_employee_feishu_identity (tenant_key, user_id),
    FOREIGN KEY (employee_id) REFERENCES org_employee (id),
    CHECK (TRIM(tenant_key) <> ''),
    CHECK (TRIM(user_id) <> '')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE org_employee_department (
    employee_id   BIGINT      NOT NULL,
    department_id BIGINT      NOT NULL,
    is_primary    BOOLEAN     NOT NULL DEFAULT FALSE,
    created_at    DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (employee_id, department_id),
    UNIQUE KEY uq_org_employee_primary_department ((CASE WHEN is_primary THEN employee_id END)),
    KEY idx_org_employee_department_members (department_id, employee_id),
    FOREIGN KEY (employee_id) REFERENCES org_employee (id),
    FOREIGN KEY (department_id) REFERENCES org_department (id),
    CHECK (is_primary IN (FALSE, TRUE))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE iam_role (
    id          BIGINT       NOT NULL AUTO_INCREMENT,
    code        VARCHAR(64)  NOT NULL,
    name        VARCHAR(128) NOT NULL,
    description TEXT,
    is_builtin  BOOLEAN      NOT NULL DEFAULT FALSE,
    is_sys      TINYINT      NOT NULL DEFAULT (is_builtin) COMMENT '是否系统预置',
    role_type   INT          COMMENT '角色类型编码',
    business_name VARCHAR(128) COMMENT '业务权限对象',
    biz_type    VARCHAR(64),
    department_id BIGINT     COMMENT '角色所属部门，与授权范围独立',
    owner_id    BIGINT,
    is_outer    BOOLEAN      NOT NULL DEFAULT FALSE,
    outer_name  VARCHAR(128),
    enabled     BOOLEAN      NOT NULL DEFAULT TRUE,
    created_by  BIGINT,
    updated_by  BIGINT,
    created_at  DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at  DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uq_iam_role_code (code),
    FOREIGN KEY (department_id) REFERENCES org_department (id),
    FOREIGN KEY (owner_id) REFERENCES org_employee (id),
    FOREIGN KEY (created_by) REFERENCES org_employee (id),
    FOREIGN KEY (updated_by) REFERENCES org_employee (id),
    CHECK (is_sys IN (0, 1)),
    CHECK (is_outer IN (FALSE, TRUE)),
    CHECK (TRIM(code) <> ''),
    CHECK (TRIM(name) <> ''),
    CHECK (is_builtin IN (FALSE, TRUE)),
    CHECK (enabled IN (FALSE, TRUE))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE iam_role_follow_up (
    role_id     BIGINT NOT NULL,
    follower_id BIGINT NOT NULL,
    PRIMARY KEY (role_id, follower_id),
    FOREIGN KEY (role_id) REFERENCES iam_role (id) ON DELETE CASCADE,
    FOREIGN KEY (follower_id) REFERENCES org_employee (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

-- 权限点由应用发布，企业管理员在角色配置时选择这些权限点。
CREATE TABLE iam_permission (
    code                      VARCHAR(100) NOT NULL,
    name                      VARCHAR(128) NOT NULL,
    supports_department_scope BOOLEAN      NOT NULL DEFAULT FALSE,
    PRIMARY KEY (code),
    CHECK (TRIM(code) <> ''),
    CHECK (TRIM(name) <> ''),
    CHECK (supports_department_scope IN (FALSE, TRUE))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE iam_role_permission (
    role_id         BIGINT       NOT NULL,
    permission_code VARCHAR(100) NOT NULL,
    PRIMARY KEY (role_id, permission_code),
    KEY idx_iam_role_permission_code (permission_code),
    FOREIGN KEY (role_id) REFERENCES iam_role (id),
    FOREIGN KEY (permission_code) REFERENCES iam_permission (code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE iam_employee_role (
    id            BIGINT      NOT NULL AUTO_INCREMENT,
    employee_id   BIGINT      NOT NULL,
    role_id       BIGINT      NOT NULL,
    scope_type    VARCHAR(20) NOT NULL,
    department_id BIGINT,
    granted_at    DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    granted_by    BIGINT,
    PRIMARY KEY (id),
    -- 全公司授权的 department_id 为空，索引将它映射为 0 去重。
    UNIQUE KEY uq_iam_employee_role_scope (employee_id, role_id, scope_type, (COALESCE(department_id, 0))),
    KEY idx_iam_employee_role_role (role_id),
    KEY idx_iam_employee_role_department (department_id),
    KEY idx_iam_employee_role_grantor (granted_by),
    FOREIGN KEY (employee_id) REFERENCES org_employee (id),
    FOREIGN KEY (role_id) REFERENCES iam_role (id),
    FOREIGN KEY (department_id) REFERENCES org_department (id),
    FOREIGN KEY (granted_by) REFERENCES org_employee (id),
    CHECK (
        (scope_type = 'COMPANY' AND department_id IS NULL)
        OR (scope_type IN ('DEPARTMENT', 'DEPARTMENT_TREE') AND department_id IS NOT NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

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

-- 自引用校验使用触发器，以便在插入时检查 MySQL 分配的自增 ID。

CREATE TRIGGER org_department_prevent_self_parent_insert
AFTER INSERT ON org_department FOR EACH ROW
BEGIN
    IF NEW.parent_id = NEW.id THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'A department cannot be its own parent';
    END IF;
END//

CREATE TRIGGER org_department_prevent_self_parent_update
BEFORE UPDATE ON org_department FOR EACH ROW
BEGIN
    IF NEW.parent_id = NEW.id THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'A department cannot be its own parent';
    END IF;
END//

CREATE TRIGGER org_employee_prevent_self_manager_insert
AFTER INSERT ON org_employee FOR EACH ROW
BEGIN
    IF NEW.manager_id = NEW.id THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'An employee cannot be their own manager';
    END IF;
END//

CREATE TRIGGER org_employee_prevent_self_manager_update
BEFORE UPDATE ON org_employee FOR EACH ROW
BEGIN
    IF NEW.manager_id = NEW.id THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'An employee cannot be their own manager';
    END IF;
END//

DELIMITER ;

INSERT INTO iam_permission (code, name, supports_department_scope) VALUES
    ('org.department.read', '查看部门', TRUE),
    ('org.department.manage', '维护部门', FALSE),
    ('org.employee.read', '查看员工', TRUE),
    ('org.employee.manage', '维护员工和任职关系', FALSE),
    ('org.role.read', '查看角色', FALSE),
    ('org.role.manage', '维护角色和角色权限', FALSE),
    ('org.account.read', '查看员工账号', FALSE),
    ('org.account.manage', '维护员工账号', FALSE),
    ('org.employee.finance.read', '查看员工财务资料', FALSE),
    ('org.employee.finance.manage', '维护员工银行资料', FALSE),
    ('org.role.assign', '为员工分配或撤销角色', FALSE);

-- 首次启动时由后端为全新库创建首个超管，密码不写入脚本。
-- 超管按内置身份获得所有权限，无需在 iam_role_permission 中逐项维护。
INSERT INTO iam_role (code, name, description, is_builtin, is_sys, enabled)
VALUES ('ORG_ADMIN', '超级管理员', '拥有全部业务权限和全公司数据范围', TRUE, 1, TRUE);

-- Java 服务中的事务规则
--
-- 同一个后端实例通过 Java 写锁串行处理组织架构写入。锁覆盖完整的数据库事务。
--
-- 顶层部门的 parent_id 为空，允许多个顶层部门。查树时按 parent_id 组装。
-- 部门移动通过递归检查祖先链，禁止将部门挂到自身或其任意后代。
-- 直属上级变更同样检查汇报链。
--
-- 普通在职员工必须恰好有一个主部门。全公司超管可以完全没有部门。
-- 冻结、停用、离职和撤权后须保留至少一名能登录的超管。
-- 调岗先清除原主部门标记，再设置新主部门。
-- 停用部门前先处理其启用的下级、在职任职关系和有效的部门范围授权。
-- 员工离职后保留档案和历史引用，其角色授权立即失效。
--
-- 每次鉴权只采用有效账号、在职员工和启用角色的授权。
-- COMPANY 作用于全公司。DEPARTMENT 作用于指定部门。
-- DEPARTMENT_TREE 作用于指定部门及其下级，部门范围仅计算启用部门。
-- 企业可按需创建部门主管角色，并通过 DEPARTMENT 分配到具体部门。
-- 部门查看按部门自身判定，员工查看按主部门或兼职部门与授权范围相交判定。
-- 应按权限点分别合并各条授权的范围。部门范围只适用于明确支持它的权限点。
-- 组织维护和角色管理的内置权限点使用全公司授权，由后端接口执行检查。
-- 授权和编辑角色权限时校验操作人可授予的权限及范围。
