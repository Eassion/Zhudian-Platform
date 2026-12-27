-- 保留未确认的历史角色类型及原始业务值，读取时兼容旧组织角色。
ALTER TABLE iam_role
    ADD COLUMN version BIGINT NOT NULL DEFAULT 1 COMMENT '角色修改版本';

UPDATE iam_role r SET role_type = 1, updated_at = updated_at
WHERE code = 'ORG_ADMIN' AND is_builtin = TRUE AND is_sys = 1
  AND role_type IS NULL AND business_name IS NULL
  AND NOT EXISTS (SELECT 1 FROM crm_project_member p WHERE p.business_roles_bm_id = r.id);

CREATE TABLE iam_role_code_sequence (
    id TINYINT NOT NULL PRIMARY KEY,
    last_number BIGINT NOT NULL,
    CHECK (id = 1),
    CHECK (last_number >= 0)
) ENGINE=InnoDB COMMENT='角色 API 名称建议序号';

-- 只采纳可安全转换的规范后缀。其他手填编码由取号时的唯一索引查询跳过。
INSERT INTO iam_role_code_sequence (id, last_number)
SELECT 1, COALESCE(MAX(CAST(SUBSTRING(code, 8) AS SIGNED)), 0)
FROM iam_role WHERE REGEXP_LIKE(code, '^roleApi[1-9][0-9]{0,17}$', 'c');
