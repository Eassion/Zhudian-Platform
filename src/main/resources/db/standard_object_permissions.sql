CREATE TABLE sys_object_action (
    object_code   VARCHAR(64) NOT NULL,
    action_code   VARCHAR(64) NOT NULL,
    action_name   VARCHAR(64) NOT NULL,
    scope_kind    TINYINT NOT NULL COMMENT '1 查看，2 可独立设置，3 无范围',
    support_batch BOOLEAN NOT NULL DEFAULT FALSE,
    sort_order    INT NOT NULL DEFAULT 0,
    enabled       BOOLEAN NOT NULL DEFAULT FALSE,
    PRIMARY KEY (object_code,action_code),
    FOREIGN KEY (object_code) REFERENCES sys_object(code),
    CHECK (scope_kind IN (1,2,3) AND (action_code='VIEW')=(scope_kind=1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin COMMENT='对象操作目录';

INSERT INTO sys_object_action VALUES
    ('expContract3X','VIEW','查看',1,TRUE,1,TRUE),
    ('expContract3X','EDIT','编辑',2,TRUE,2,TRUE),
    ('paymentApp3X','VIEW','查看',1,TRUE,1,TRUE);

ALTER TABLE iam_permission_group
    ADD code VARCHAR(64),
    ADD description VARCHAR(500),
    ADD version BIGINT NOT NULL DEFAULT 1,
    ADD created_by BIGINT,
    ADD created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    ADD updated_by BIGINT,
    ADD updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6);

UPDATE iam_permission_group SET code=CONCAT('authGroup',id);
ALTER TABLE iam_permission_group MODIFY code VARCHAR(64) NOT NULL, ADD UNIQUE KEY (code);

CREATE TABLE iam_group_object (
    group_id BIGINT NOT NULL,
    object_code VARCHAR(64) NOT NULL,
    scope_type VARCHAR(20) COMMENT '查看范围，未授权查看时为空',
    PRIMARY KEY (group_id,object_code),
    FOREIGN KEY (group_id) REFERENCES iam_permission_group(id) ON DELETE CASCADE,
    FOREIGN KEY (object_code) REFERENCES sys_object(code),
    CHECK (scope_type IN ('SELF','DEPARTMENT','DEPARTMENT_TREE','COMPANY','CUSTOM','CUSTOM_TREE'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin COMMENT='权限组选中对象';

INSERT INTO iam_group_object
SELECT group_id,object_code,MAX(CASE WHEN action_code='VIEW' THEN scope_type END)
FROM iam_group_action GROUP BY group_id,object_code;

ALTER TABLE iam_group_action
    DROP CHECK iam_group_action_chk_2,
    MODIFY scope_type VARCHAR(20) NULL COMMENT '独立操作范围，空值跟随查看',
    ADD UNIQUE KEY uq_group_action (group_id,object_code,action_code,(COALESCE(department_id,0))),
    ADD FOREIGN KEY (group_id,object_code) REFERENCES iam_group_object(group_id,object_code) ON DELETE CASCADE,
    ADD FOREIGN KEY (object_code,action_code) REFERENCES sys_object_action(object_code,action_code);

UPDATE iam_group_action SET scope_type=NULL WHERE action_code='VIEW';

ALTER TABLE iam_group_action
    DROP INDEX uq_group_action_scope,
    ADD CHECK ((action_code='VIEW' AND scope_type IS NULL)
        OR (action_code<>'VIEW' AND (
            (department_id IS NULL AND (scope_type IS NULL OR scope_type IN ('SELF','DEPARTMENT','DEPARTMENT_TREE','COMPANY')))
            OR (department_id IS NOT NULL AND scope_type IS NOT NULL AND scope_type IN ('CUSTOM','CUSTOM_TREE')))));
