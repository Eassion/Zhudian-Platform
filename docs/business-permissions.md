# 标准权限组数据库设计

[Flyway V4 迁移](../src/main/resources/db/migration/V4__standard_permission_groups.sql) 在 V3 后自动执行，初始化对象目录，不预授任何权限。现有组织管理继续使用 `iam_role_permission` 和已有超管规则。

## [V6 标准权限组](../doc/组织架构权限组管理后端设计.md)

| 表 | 字段 | 一行表示什么 |
|---|---|---|
| `sys_object` | `code`, `name`, `table_name`, `parent_code` | 业务对象及其主子关系，沿用对象 API 编码 |
| `sys_object_action` | `object_code, action_code, action_name, scope_kind, support_batch, sort_order, enabled` | 对象操作定义 |
| `iam_group_object` | `group_id, object_code, scope_type` | 已选对象和查看范围，可仅选择对象 |
| `iam_permission_group` | `id, code, name, description, enabled, version, created_by, created_at, updated_by, updated_at` | 一个可整体启停的标准权限组 |
| `iam_group_member` | `group_id`, `employee_id`, `department_id`, `role_id` | 组内的一个员工、部门或组织角色，后三列必须且只能填一列 |
| `iam_group_action` | `group_id`, `object_code`, `action_code`, `scope_type`, `department_id` | 一个组对某个对象的一项操作及其数据范围 |

成员表的部门决定**谁获得权限**，操作表的部门决定**能操作哪个部门的数据**。操作表中的部门仅兼容历史授权。

## 授权对象和成员

- 授权弹窗只列出 `parent_code IS NULL` 的顶层对象。按 `iam_group_object` 的选择记录，区分已选和可选。服务端保存时校验顶层对象及其支持的操作。明细通过 `master_id` 回到主单检查权限。
- [V3 业务表](business-tables.md)有 101 个顶层对象、69 个子对象。红圈截图多出的“付款管理”在 V3 中没有对应表，暂不登记。初始化后新增对象应随建表迁移一起登记。
- 沿用有效账号、在职员工和超管判定。普通员工通过本人、有效直接任职部门或启用的非内置标准角色匹配启用组。部门成员包括兼职。角色取自 `iam_employee_role`，通过角色获得的操作范围还要与该次角色授权范围取交集。
- 第一版不按项目成员或字段授权。菜单和业务类型筛选由导航模块处理，接口独立校验权限。

## 查看与操作范围

`VIEW` 授权行的范围固定为空，查看范围取自 `iam_group_object`。编辑范围为空时跟随查看，非空时与查看范围取交集。以下最后两项仅兼容历史记录。

| scope_type | 判断条件 | 操作表 department_id |
|---|---|---|
| SELF | 记录的 `owner_id` 是当前员工 | 空 |
| DEPARTMENT | `dept_id` 是员工主部门 | 空 |
| DEPARTMENT_TREE | `dept_id` 是主部门或其下级 | 空 |
| COMPANY | 全企业 | 空 |
| CUSTOM | `dept_id` 是指定部门 | 必填 |
| CUSTOM_TREE | `dept_id` 是指定部门或其下级 | 必填 |

指定多个部门时每个部门写一行。部门停用或缺少必要的主部门时，对应部门规则不生效。数据库约束负责成员互斥、引用有效、范围与部门组合及授权去重。删除组会级联清除成员和操作。保存范围时应在同一事务内替换旧授权。

普通员工无匹配授权时拒绝。先在同一组、同一成员来源内判断对象、操作和记录范围，再合并各组允许的记录。对已有记录的编辑、删除和导出须同时满足同组的查看范围。列表、详情、附件和批量处理都应用对应范围。新建按拟保存的归属校验，更换负责人或部门还要检查分配权限和目标范围。

## 支出合同示例

员工通过部门获得全企业查看权限，又通过个人授权获得本人合同的查看和编辑权限。预期甲、乙两份合同都可查看，只有本人负责的甲合同可编辑。示例仅演示这两条授权路径，省略登录流程。执行后回滚示例数据。

```sql
START TRANSACTION;
INSERT INTO org_department (code, name) VALUES ('DEMO_D01', '示例工程部');
SET @dept = LAST_INSERT_ID();
INSERT INTO org_employee (employee_no, name, employment_status) VALUES ('DEMO_E01', '甲', 'ACTIVE');
SET @emp = LAST_INSERT_ID();
INSERT INTO org_employee (employee_no, name, employment_status) VALUES ('DEMO_E02', '乙', 'ACTIVE');
SET @other = LAST_INSERT_ID();
INSERT INTO org_employee_department (employee_id, department_id, is_primary) VALUES (@emp, @dept, TRUE);
INSERT INTO crm_expense_contract (owner_id, name) VALUES (@emp, '甲合同'), (@other, '乙合同');

INSERT INTO iam_permission_group (code,name) VALUES ('demoReader','合同查阅示例');
SET @reader = LAST_INSERT_ID();
INSERT INTO iam_permission_group (code,name) VALUES ('demoEditor','合同经办示例');
SET @editor = LAST_INSERT_ID();
INSERT INTO iam_group_member (group_id, department_id) VALUES (@reader, @dept);
INSERT INTO iam_group_member (group_id, employee_id) VALUES (@editor, @emp);
INSERT INTO iam_group_object (group_id,object_code,scope_type)
VALUES (@reader,'expContract3X','COMPANY'), (@editor,'expContract3X','SELF');
INSERT INTO iam_group_action (group_id, object_code, action_code, scope_type)
VALUES (@reader, 'expContract3X', 'VIEW', NULL),
       (@editor, 'expContract3X', 'VIEW', NULL),
       (@editor, 'expContract3X', 'EDIT', 'SELF');

WITH grants_by_group AS (
    SELECT c.id, c.name, g.id AS group_id,
           MAX(a.action_code = 'VIEW') AS can_view,
           MAX(a.action_code = 'EDIT') AS can_edit
    FROM crm_expense_contract c
    JOIN iam_group_action a ON a.object_code = 'expContract3X'
    JOIN iam_group_object o ON o.group_id=a.group_id AND o.object_code=a.object_code
    JOIN iam_permission_group g ON g.id = a.group_id AND g.enabled
    JOIN iam_group_member m ON m.group_id = g.id
    WHERE c.owner_id IN (@emp, @other) AND g.id IN (@reader, @editor)
      AND (m.employee_id = @emp OR EXISTS (
          SELECT 1 FROM org_employee_department ed
          JOIN org_department d ON d.id = ed.department_id AND d.enabled
          WHERE ed.employee_id = @emp AND ed.department_id = m.department_id
      ))
      AND (COALESCE(a.scope_type,o.scope_type) = 'COMPANY' OR (COALESCE(a.scope_type,o.scope_type) = 'SELF' AND c.owner_id = @emp))
    GROUP BY c.id, c.name, g.id
)
SELECT name, MAX(can_view) AS can_view, MAX(can_view AND can_edit) AS can_edit
FROM grants_by_group GROUP BY id, name ORDER BY id;
ROLLBACK;
```
