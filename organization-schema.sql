-- CRM 单企业组织架构
-- MySQL 8.4。请在已选中的空数据库执行此初始化脚本。
-- 表统一使用 InnoDB 和 utf8mb4，名称及编号的比较区分大小写。
-- iam_account 保存登录身份、密码哈希及账号状态。
-- DATETIME(6) 按 UTC 保存，应用的 MySQL 连接会话统一使用 +00:00。

CREATE TABLE iam_account (
    id          BIGINT       NOT NULL AUTO_INCREMENT,
    login_name  VARCHAR(128) NOT NULL,
    password_hash VARCHAR(255),
    status      VARCHAR(16)  NOT NULL DEFAULT 'PENDING',
    created_at  DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at  DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uq_iam_account_login_name (login_name),
    CHECK (TRIM(login_name) <> ''),
    CHECK (status IN ('PENDING', 'ACTIVE', 'FROZEN', 'DISABLED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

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

CREATE TABLE org_department (
    id          BIGINT       NOT NULL AUTO_INCREMENT,
    parent_id   BIGINT,
    code        VARCHAR(64)  NOT NULL,
    name        VARCHAR(128) NOT NULL,
    description TEXT,
    enabled     BOOLEAN      NOT NULL DEFAULT TRUE,
    sort_order  INT          NOT NULL DEFAULT 0,
    created_at  DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at  DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uq_org_department_code (code),
    UNIQUE KEY uq_org_department_sibling_name (parent_id, name),
    -- 顶层部门的 parent_id 为空，需要单独去重。
    UNIQUE KEY uq_org_department_root_name ((CASE WHEN parent_id IS NULL THEN name END)),
    KEY idx_org_department_tree (parent_id, sort_order, id),
    FOREIGN KEY (parent_id) REFERENCES org_department (id),
    CHECK (TRIM(code) <> ''),
    CHECK (TRIM(name) <> ''),
    CHECK (enabled IN (FALSE, TRUE))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE org_employee (
    id                BIGINT       NOT NULL AUTO_INCREMENT,
    account_id        BIGINT,
    employee_no       VARCHAR(64)  NOT NULL,
    name              VARCHAR(128) NOT NULL,
    manager_id        BIGINT,
    job_title         VARCHAR(128),
    employment_status VARCHAR(16)  NOT NULL DEFAULT 'PENDING',
    entry_date        DATE,
    phone             VARCHAR(32),
    email             VARCHAR(254) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_ci,
    created_at        DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at        DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uq_org_employee_account (account_id),
    UNIQUE KEY uq_org_employee_no (employee_no),
    UNIQUE KEY uq_org_employee_email (email),
    KEY idx_org_employee_manager (manager_id),
    FOREIGN KEY (account_id) REFERENCES iam_account (id),
    FOREIGN KEY (manager_id) REFERENCES org_employee (id),
    CHECK (TRIM(employee_no) <> ''),
    CHECK (TRIM(name) <> ''),
    CHECK (employment_status IN ('PENDING', 'ACTIVE', 'LEFT'))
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
    enabled     BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at  DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at  DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uq_iam_role_code (code),
    CHECK (TRIM(code) <> ''),
    CHECK (TRIM(name) <> ''),
    CHECK (is_builtin IN (FALSE, TRUE)),
    CHECK (enabled IN (FALSE, TRUE))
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

-- 自引用校验使用触发器，以便在插入时检查 MySQL 分配的自增 ID。
DELIMITER //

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
    ('org.role.assign', '为员工分配或撤销角色', FALSE);

-- Java 服务中的事务规则
--
-- 同一个后端实例通过 Java 写锁串行处理组织架构写入。锁覆盖完整的数据库事务。
--
-- 顶层部门的 parent_id 为空，允许多个顶层部门。查树时按 parent_id 组装。
-- 部门移动通过递归检查祖先链，禁止将部门挂到自身或其任意后代。
-- 直属上级变更同样检查汇报链。
--
-- 员工入职、调岗和移除部门关系时，在同一事务内确保在职员工恰好有一个主部门。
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
