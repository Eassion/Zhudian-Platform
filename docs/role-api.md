# 角色、权限与员工授权接口设计

[接口设计索引](api-design.md) · [员工任职](employee-api.md) · [部门管理](department-api.md) · [登录账号](employee-account-api.md)

角色定义允许执行的操作。员工授权记录把角色授给员工，并指定生效范围。角色的所属部门 `iam_role.department_id` 只表示归属，实际授权范围取自 `iam_employee_role.scope_type` 和 `department_id`。

## 权限判定

| 能力 | 接口要求的全公司权限 |
| --- | --- |
| 查询权限点、角色、员工授权 | `org.role.read` |
| 新建或修改自定义角色 | `org.role.manage` |
| 授予或撤销员工角色 | `org.role.assign` |

三个权限独立检查。普通操作者还必须拥有所管理权限点的全公司权限。只有部门范围的查看能力时，不能再把该能力授给他人。内置角色的授予和撤销只允许超管执行。

### 数据范围如何生效

组织接口根据本次操作所需的权限点查询有效授权。普通员工通过 `iam_employee_role → iam_role → iam_role_permission → iam_permission` 取得结果，停用角色不生效。有效超管直接取得全公司范围。

| `scopeType` | 提交 `departmentId` | 生效范围 |
| --- | --- | --- |
| `COMPANY` | 省略或 null | 全公司。命中任一全公司授权即覆盖其他局部授权 |
| `DEPARTMENT` | 必填，部门须启用 | 仅指定部门 |
| `DEPARTMENT_TREE` | 必填，部门须启用 | 指定部门及沿启用节点能到达的下级 |

对于支持部门范围的权限点，服务端将所有单部门和部门树授权取并集。部门树由启用的父子关系广度优先展开，并按部门 ID 去重。没有有效授权返回 403。具体记录超出可见范围时，部门和员工详情返回 404。

例如角色同时包含 `org.employee.read` 和 `org.employee.manage`，授权范围为业务部及下级。该员工能查看范围内员工，不能据此维护员工。当前授予接口可保存这一组合，实际鉴权时只有支持部门范围的权限点在局部生效。

## 角色定义

### 查询权限点

`GET /api/org/permissions` · `org.role.read` · 200

无需参数。按权限编码升序返回 `iam_permission` 全部记录，每项包含 `code`、`name`、`supportsDepartmentScope`。角色编辑器可用此结果生成选项。是否有权授予仍由写接口校验。

```json
[{"code":"org.employee.read","name":"查看员工","supportsDepartmentScope":true}]
```

初始化脚本中只有 `org.department.read`、`org.employee.read` 支持部门范围。部门维护、员工维护、三项角色权限及账号和财务读写权限均要求全公司授权。

### 查询角色列表

`GET /api/org/roles` · `org.role.read` · 200

无需参数。返回角色数组，包含停用角色。内置角色排在前面，同组按 ID 升序。每项字段与下方详情中的 `role` 相同。编辑权限前需要先读取详情，列表未返回权限集合。

### 查询角色详情

`GET /api/org/roles/{id}` · `org.role.read` · 200

按角色 ID 查找，角色不存在返回 404。自定义角色读取 `iam_role_permission`。内置超管角色 `ORG_ADMIN` 动态返回全部已登记权限点，即使没有逐条配置角色权限关联也生效。

```json
{
  "role": {
    "id": 7, "code": "SALES_READER", "name": "业务查看员",
    "description": "查看组织及人员", "builtin": false, "enabled": true
  },
  "permissionCodes": ["org.department.read", "org.employee.read"]
}
```

### 新建自定义角色

`POST /api/org/roles` · `org.role.manage` · 201，返回角色详情和 Location

```json
{
  "code": "SALES_READER", "name": "业务查看员",
  "description": "查看组织及人员", "enabled": true,
  "permissionCodes": ["org.department.read", "org.employee.read"]
}
```

| 新建和更新共用字段 | 约束 |
| --- | --- |
| `code` | 非空白字符串，最多 64 个字符，去首尾空白，唯一 |
| `name` | 非空白字符串，最多 128 个字符，去首尾空白 |
| `description` | 可空，最多 8000 个字符 |
| `enabled` | 可选布尔值，新建默认 true，更新时省略则保持原值 |
| `permissionCodes` | 必填字符串数组，按集合去重。每项非空白且不超过 100 个字符，允许空数组 |

先拒绝保留编码 `ORG_ADMIN`，再校验每个编码已登记且操作者有权分配。通过后在同一事务中插入 `iam_role` 和权限关联。未知权限点返回 400，超出可分配范围返回 403，保留或重复的角色编码返回 409。

### 编辑或停用自定义角色

`PUT /api/org/roles/{id}` · `org.role.manage` · 200，返回角色详情

提交与新建相同的完整请求结构。必须回传原编码和完整权限集合。`permissionCodes: []` 清空该角色的全部权限，省略描述会清空描述。停用但希望保留权限配置时，传 `enabled=false` 并保留原权限集合。

1. 锁定内置角色记录后检查操作权限。目标不存在返回 404，修改内置角色或更改编码返回 409。
2. 分别校验操作者是否有权管理原权限和目标权限。即使只删除某项权限，也需要拥有相应全公司权限。
3. 更新角色和审计人，删除旧集合独有的关联，插入新集合独有的关联。任一写入失败则整体回滚。
4. 停用角色保留员工授权记录。再次启用后仍满足范围条件的授权重新生效。后续组织请求会重新查询权限，无需重新登录。

## 员工授权

### 查询员工角色分配

`GET /api/org/employees/{id}/roles` · `org.role.read` · 200

路径参数为员工 ID。校验员工存在后按授权 ID 升序返回分配数组，未分配时返回 `[]`，员工不存在返回 404。该查询展示已保存的分配，包含停用角色的记录。`id` 是撤销时需要的 `grantId`。

```json
[
  {
    "id": 301, "employeeId": 101, "roleId": 7, "roleName": "业务查看员",
    "scopeType": "DEPARTMENT_TREE", "departmentId": 11,
    "grantedAt": "2026-12-01T09:30:00", "grantedBy": 1
  }
]
```

`grantedBy` 是授权人的员工 ID，系统初始化时可空。`grantedAt` 是数据库生成的授权时间。

### 授予角色及数据范围

`POST /api/org/employees/{id}/roles` · `org.role.assign` · 201，返回一条授权对象

```json
{"roleId":7,"scopeType":"DEPARTMENT_TREE","departmentId":11}
```

`roleId` 为必填正整数，`scopeType` 必填，部门参数遵循上方范围表。服务端在组织写事务中检查员工、角色、范围和委派权限，再将操作者记为 `granted_by`。

| 条件 | 结果 |
| --- | --- |
| 员工、角色或指定部门不存在 | 404 |
| 非在职员工、停用角色、停用的范围部门 | 409 |
| 全公司范围带部门、局部范围缺部门或内置角色使用局部范围 | 400 |
| 无权分配角色权限点或普通操作者尝试授予内置角色 | 403 |
| 相同员工、角色、范围类型和范围部门已存在 | 409，数据库唯一键把全公司范围的 null 映射为 0 去重 |

授权不会自动开通登录账号，也不要求员工任职于被授予的范围部门。需要授予第二名超管时，先让在职员工拥有可用账号，再用内置角色的实际 ID 和 `COMPANY` 授权。此后可通过调岗接口清空其全部任职。

### 撤销一条角色分配

`DELETE /api/org/employees/{id}/roles/{grantId}` · `org.role.assign` · 204，无响应体

同时按员工 ID 和授权 ID 查找分配。路径中的两者不匹配或记录已删除时返回 404。校验角色当前权限是否可由操作者分配，再删除指定行。该员工的其他分配保留，因此仍可能通过另一个角色拥有相同权限。

撤销超管身份前还要检查剩余有效超管数，以及目标员工能否按普通员工规则在职。仍在职但未设主部门的超管应先安排启用的主部门，且其余任职也要有效，否则返回 409。

## 最后一名超管保护

有效超管必须同时满足在职、账号启用且已设密码、持有启用的内置 `ORG_ADMIN` 角色、授权范围为 `COMPANY` 且部门为空。登录名不决定超管身份。

冻结或停用账号、转为非在职、撤销超管授权都可能使有效超管减少。对应写事务先对同一条内置角色记录执行 `FOR UPDATE`，再检查是否存在另一名有效超管。若本次操作将使有效超管归零，返回 409。多实例并发时后获得锁的事务会按前一事务提交后的状态重新判断。

## 验收场景

| 场景 | 预期结果 |
| --- | --- |
| 角色只获得部门范围授权，包含全公司维护权限点 | 部门范围支持的读取可用，维护请求仍返回 403 |
| 同一角色分配给两个部门，撤销其中一条 | 另一部门的授权保留 |
| 普通管理员编辑含有超出本人权限的角色 | 即使目标权限集合为空，也返回 403 |
| 超管没有主部门时撤销其授权 | 在职时返回 409。安排主部门并确保还有其他有效超管后才可撤销 |

实现入口见 [RoleController](../src/main/java/com/crm/organization/controller/RoleController.java)、[RoleService](../src/main/java/com/crm/organization/service/RoleService.java)、[RoleRepository](../src/main/java/com/crm/organization/repository/RoleRepository.java) 和 [OrganizationAccess](../src/main/java/com/crm/organization/service/OrganizationAccess.java)。
