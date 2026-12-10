-- 在已初始化的 CRM 数据库执行一次。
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
