-- 标准权限组。初始化对象目录，不预授权限。
SET NAMES utf8mb4;

CREATE TABLE sys_object (
    code        VARCHAR(64)  NOT NULL COMMENT '业务对象 API 编码',
    name        VARCHAR(128) NOT NULL,
    table_name  VARCHAR(64)  NOT NULL,
    parent_code VARCHAR(64)  COMMENT '主对象编码，顶层对象为空',
    PRIMARY KEY (code),
    UNIQUE KEY (table_name),
    FOREIGN KEY (parent_code) REFERENCES sys_object (code),
    CHECK (TRIM(code) <> '' AND TRIM(name) <> '' AND TRIM(table_name) <> ''),
    CHECK (parent_code <> code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin COMMENT='业务对象';

-- 只在初始化时解析 V3 的表注释。先登记主对象，再通过 master_id 外键登记明细。
INSERT INTO sys_object (code, name, table_name)
SELECT SUBSTRING_INDEX(table_comment, ' · ', -1), SUBSTRING_INDEX(table_comment, ' · ', 1), table_name
FROM information_schema.tables
WHERE table_schema = DATABASE() AND table_type = 'BASE TABLE' AND LEFT(table_name, 4) = 'crm_'
  AND SUBSTRING_INDEX(SUBSTRING_INDEX(table_comment, ' · ', 2), ' · ', -1)
      IN ('标准对象', '主子对象', '树形对象');

INSERT INTO sys_object (code, name, table_name, parent_code)
SELECT SUBSTRING_INDEX(t.table_comment, ' · ', -1), SUBSTRING_INDEX(t.table_comment, ' · ', 1),
       t.table_name, p.code
FROM information_schema.tables t
JOIN information_schema.key_column_usage k
  ON k.table_schema = t.table_schema AND k.table_name = t.table_name AND k.column_name = 'master_id'
JOIN sys_object p ON p.table_name = k.referenced_table_name
WHERE t.table_schema = DATABASE() AND k.referenced_table_schema = DATABASE()
  AND LEFT(t.table_name, 4) = 'crm_' AND k.referenced_column_name = 'id'
  AND SUBSTRING_INDEX(SUBSTRING_INDEX(t.table_comment, ' · ', 2), ' · ', -1)
      IN ('子对象', '树形子对象');

CREATE TABLE iam_permission_group (
    id      BIGINT       NOT NULL AUTO_INCREMENT,
    name    VARCHAR(128) NOT NULL,
    enabled BOOLEAN      NOT NULL DEFAULT TRUE,
    PRIMARY KEY (id),
    UNIQUE KEY (name),
    CHECK (TRIM(name) <> ''),
    CHECK (enabled IN (FALSE, TRUE))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin COMMENT='标准权限组';

-- 每行指定一个员工、部门或组织角色，同一组内各自去重。
CREATE TABLE iam_group_member (
    group_id      BIGINT NOT NULL,
    employee_id   BIGINT,
    department_id BIGINT,
    role_id       BIGINT,
    UNIQUE KEY (group_id, employee_id),
    UNIQUE KEY (group_id, department_id),
    UNIQUE KEY (group_id, role_id),
    FOREIGN KEY (group_id) REFERENCES iam_permission_group (id) ON DELETE CASCADE,
    FOREIGN KEY (employee_id) REFERENCES org_employee (id),
    FOREIGN KEY (department_id) REFERENCES org_department (id),
    FOREIGN KEY (role_id) REFERENCES iam_role (id),
    CHECK ((employee_id IS NOT NULL) + (department_id IS NOT NULL) + (role_id IS NOT NULL) = 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin COMMENT='标准权限组成员';

-- 服务端仅允许对顶层对象授权。VIEW 是查看范围。每个操作单独授权，指定多个部门时每个部门一行。
CREATE TABLE iam_group_action (
    group_id      BIGINT      NOT NULL,
    object_code   VARCHAR(64) NOT NULL,
    action_code   VARCHAR(64) NOT NULL COMMENT 'VIEW、EDIT、EXPORT 或业务自定义操作',
    scope_type    VARCHAR(20) NOT NULL COMMENT '本人、主部门、主部门树、全企业、指定部门或指定部门树',
    department_id BIGINT      COMMENT '仅指定部门或指定部门树时填写',
    UNIQUE KEY uq_group_action_scope (group_id, object_code, action_code, scope_type, (COALESCE(department_id, 0))),
    FOREIGN KEY (group_id) REFERENCES iam_permission_group (id) ON DELETE CASCADE,
    FOREIGN KEY (object_code) REFERENCES sys_object (code),
    FOREIGN KEY (department_id) REFERENCES org_department (id),
    CHECK (TRIM(action_code) <> ''),
    CHECK ((scope_type IN ('SELF', 'DEPARTMENT', 'DEPARTMENT_TREE', 'COMPANY') AND department_id IS NULL)
        OR (scope_type IN ('CUSTOM', 'CUSTOM_TREE') AND department_id IS NOT NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin COMMENT='业务操作与数据范围';
