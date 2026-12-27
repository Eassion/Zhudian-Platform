# 角色、权限与员工授权接口设计

[接口设计索引](api-design.md) · [员工任职](employee-api.md) · [部门管理](department-api.md) · [登录账号](employee-account-api.md)

角色定义允许执行的操作。员工授权记录把角色授给员工，并指定生效范围。角色的所属部门 `iam_role.department_id` 只表示归属，实际授权范围取自 `iam_employee_role.scope_type` 和 `department_id`。

## 权限判定

| 能力 | 接口要求的全公司权限 |
| --- | --- |
| 查询权限点、角色、员工授权 | `org.role.read` |
| 获取建议编码和业务候选，新建、复制保存、修改或删除自定义角色 | `org.role.manage` |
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

无参时返回全部角色数组，包含停用角色，内置优先、同组按 ID 升序。每项与详情中的 `role` 相同，列表不含权限集合。无匹配返回 `[]`。例如 `GET /api/org/roles?roleType=BUSINESS&keyword=项目`。

| 可选参数 | 含义 |
| --- | --- |
| `roleType` | `STANDARD` 或 `BUSINESS`，省略时含待核实类型。非法值返回 400 |
| `keyword` | 去首尾空白，最多 128 字，空白不过滤。区分大小写，在名称或 API 名称中查找字面子串，`%`、`_` 无通配含义。与类型条件同时生效 |

### 查询角色详情

`GET /api/org/roles/{id}` · `org.role.read` · 200

不存在返回 404。自定义角色读取 `iam_role_permission`，内置超管 `ORG_ADMIN` 动态返回全部登记权限点。审计人取员工 ID，系统数据可为空。`version` 是十进制字符串，编辑时原样回传。

```json
{
  "role": {
    "id": 52, "code": "roleApi352", "name": "项目经理",
    "description": "负责项目管理", "builtin": false, "isSys": false, "enabled": true,
    "roleType": "BUSINESS", "businessCode": "project3X__bm", "businessName": "项目成员",
    "createdBy": 12, "updatedBy": 12, "createdAt": "2026-12-01T09:30:00",
    "updatedAt": "2026-12-01T09:30:00", "version": "1"
  },
  "permissionCodes": []
}
```

标准角色的两个业务字段均为 null。无类型、无业务值且无项目成员引用的旧角色按标准角色展示。无法识别的类型返回 null。业务对象目录项缺失时保留业务编码，中文名为 null。

### 获取建议编码

`GET /api/org/roles/suggested-code` · `org.role.manage` · 200

返回 `{"code":"roleApi352"}`，响应禁止缓存。每次调用分配新序号，允许跳号，不占用角色记录。进入新建、复制页面及“保存并新建”成功后调用。建议编码可改，最终保存时以数据库唯一约束为准。

### 查询关联业务

`GET /api/org/roles/business-options` · `org.role.manage` · 200

返回 `[{"code":"project3X__bm","name":"项目成员"}]`。只开放目录中已支持角色关联的对象，包含符合条件的子对象。无候选返回 `[]`。角色关联业务不授予项目访问权限。

### 新建自定义角色

`POST /api/org/roles` · `org.role.manage` · 201，返回角色详情和 `Location`

```json
{
  "name": "项目经理", "code": "roleApi352", "description": "负责项目管理",
  "roleType": "BUSINESS", "businessCode": "project3X__bm", "permissionCodes": []
}
```

新页面显式传 `roleType`，标准角色示例为 `{"name":"资料员","code":"roleApi353","roleType":"STANDARD"}`。从 `role.id` 取新 ID。

| 字段 | 基本信息创建规则 |
| --- | --- |
| `name`、`code` | 必填，去首尾空白后分别为 1～10 字和 1～64 字。编码全局唯一，重复或使用 `ORG_ADMIN` 返回 409 |
| `description` | 可空，最多 8000 字符 |
| `roleType`、`businessCode` | 默认 `STANDARD`，业务编码省略或为 null。`BUSINESS` 必须提交有效候选编码，保存时重新验证。参数错误返回 400 |
| `enabled`、`permissionCodes` | 新角色默认启用，权限为空。禁止提交 false 或非空权限集合。内置、系统预置及审计字段由服务端维护 |

**复制角色**　先用读权限查询来源详情，再取新编码。前端给名称追加“副本”，超长时由用户修改。POST 额外传 `copyFromRoleId`，要求同时具有读取和管理权限。来源不存在返回 404。服务端只保存请求中校验通过的基本信息，不继承权限点、员工关系、权限组、业务引用或跟进人。

**旧版 POST 兼容**　只传旧字段且显式传 `permissionCodes` 时仍按标准角色创建，支持原 128 字名称上限、可选启用状态和权限集合。传入 `roleType`、`businessCode` 或 `copyFromRoleId` 任一字段即按新规则处理。旧请求中权限编码必须已登记且可委派，未知返回 400，越权返回 403。

```json
{"code":"SALES_READER","name":"业务查看员","enabled":true,"permissionCodes":["org.employee.read"]}
```

### 编辑基本信息

`PATCH /api/org/roles/{id}` · `org.role.manage` · 200，返回最新详情

```json
{"version":"1","name":"项目负责人","description":null}
```

`version` 必填，名称和描述至少提交一项。未传字段保持原值，描述传 null 表示清空，改名限 10 字，原有超长名称可原样保留。禁止提交其他字段，参数错误返回 400。启用状态、授权范围和权限点不变。版本过期返回 409，刷新后确认差异再保存。

PATCH、PUT、DELETE 均检查现有权限点的可委派范围。无权管理返回 403，角色不存在返回 404，内置或系统预置角色返回 409。

### 删除角色

`DELETE /api/org/roles/{id}` · `org.role.manage` · 204，无响应体

前端确认后发起。按员工授权、项目成员、权限组顺序检查，任一引用尚在均返回 409 及解除提示，包含停用关系。允许删除时在同一事务内清理权限点关联、角色行和跟进人。重复删除返回 404。

### 编辑或停用自定义角色

`PUT /api/org/roles/{id}` · `org.role.manage` · 200，返回角色详情

沿用旧版 POST 字段。必须回传原编码、名称和完整权限集合。改名限 10 字，原有超长名称可保留。禁止提交角色类型及关联业务。建议传入 `version` 检查冲突，旧客户端省略时不校验读取时版本。成功后版本递增。`permissionCodes: []` 清空该角色的全部权限，省略描述会清空描述。停用但希望保留权限配置时，传 `enabled=false` 并保留原权限集合。

1. 锁定内置角色记录后检查操作权限。目标不存在返回 404，修改内置、系统预置角色或更改编码返回 409。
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
