-- V4 定义两个 CHECK，V7 添加第三个图标约束。
ALTER TABLE sys_object DROP CHECK sys_object_chk_3,
    ADD CONSTRAINT chk_icon_transition CHECK (
        (icon IS NULL AND icon_color IS NULL) OR
        (icon IS NOT NULL AND TRIM(icon)<>'' AND icon_color IS NOT NULL AND
         icon_color IN ('#E5484D','#3370FF','#13BF83','#FF8800','#8055D9','#FF4D4F','#1890FF','#FF9138','#745BF7')));

UPDATE sys_object SET config_version=config_version+1, icon_color=CASE icon_color
    WHEN '#E5484D' THEN '#FF4D4F'
    WHEN '#3370FF' THEN '#1890FF'
    WHEN '#FF8800' THEN '#FF9138'
    WHEN '#8055D9' THEN '#745BF7'
END WHERE icon_color IN ('#E5484D','#3370FF','#FF8800','#8055D9');

ALTER TABLE sys_object DROP CHECK chk_icon_transition,
    ADD CONSTRAINT chk_object_icon CHECK (
        (icon IS NULL AND icon_color IS NULL) OR
        (icon IS NOT NULL AND TRIM(icon)<>'' AND icon_color IS NOT NULL AND
         icon_color IN ('#FF4D4F','#1890FF','#13BF83','#FF9138','#745BF7')));
