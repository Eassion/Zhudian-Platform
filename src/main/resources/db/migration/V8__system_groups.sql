ALTER TABLE iam_permission_group
    ADD system_key VARCHAR(32) NULL UNIQUE,
    ADD sort_order INT NOT NULL DEFAULT 0,
    ADD CHECK (system_key IN ('ENTERPRISE_OWNER','ENTERPRISE_ADMIN','EMPLOYEE',
        'DEPARTMENT_OWNER','DEPARTMENT_ADMIN','SUPER_ADMIN'));

INSERT INTO iam_permission_group(system_key,sort_order,code,name,enabled) VALUES
 ('ENTERPRISE_OWNER',10,'ent_manager','企业负责人',FALSE),
 ('ENTERPRISE_ADMIN',20,'ent_admin','企业管理员',FALSE),
 ('EMPLOYEE',30,'employee','员工',FALSE),
 ('DEPARTMENT_OWNER',40,'dept_manager','部门负责人',FALSE),
 ('DEPARTMENT_ADMIN',50,'dept_admin','部门管理员',FALSE),
 ('SUPER_ADMIN',60,'administrator','超级管理员',TRUE);
