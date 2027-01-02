-- 停写升级。现有动作均由 V9 或更早版本授予，先保留原资格再切换新增行默认值。
ALTER TABLE iam_group_action ADD display_only BOOLEAN NOT NULL DEFAULT FALSE,
    ADD CHECK (display_only IN (0,1));
ALTER TABLE iam_group_action ALTER COLUMN display_only SET DEFAULT TRUE;

ALTER TABLE sys_object_action ADD config_enabled BOOLEAN NOT NULL DEFAULT FALSE,
    ADD CHECK (config_enabled IN (0,1));

-- V9 只有 VIEW、合同列表/详情/编辑、付款申请列表默认开放执行。尊重这些项的人工关闭。
UPDATE sys_object_action SET config_enabled = enabled OR NOT (
    action_code='VIEW'
    OR (object_code='expContract3X' AND action_code IN ('LIST','DETAIL','EDIT'))
    OR (object_code='paymentApp3X' AND action_code='LIST')
);
