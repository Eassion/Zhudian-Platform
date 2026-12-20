# 员工档案与任职接口设计

[接口设计索引](api-design.md) · [账号与飞书](employee-account-api.md) · [部门管理](department-api.md) · [角色与授权](role-api.md)

员工档案保存个人资料和直属上级。主部门、兼职部门由任职表保存，部门主管由主管表保存。修改直属上级、调岗、设置主管分别走独立接口。建档和编辑均支持[组合保存](employee-management-design.md#03-新建员工及关联信息)，可同时提交任职、账号和授权。

## 权限与数据结构

查询需要 `org.employee.read`，按[角色授权范围](role-api.md#数据范围如何生效)裁剪结果。三个写接口需要全公司 `org.employee.manage`。目标员工持有超管授权时，只有有效超管可以编辑其档案或任职，即使目标账号已冻结也适用。写接口在同一事务内检查权限和业务条件。

| 字段 | 类型与限制 | 读取和写入规则 |
| --- | --- | --- |
| `id` | 正整数 | 由数据库生成，新建时不传 |
| `employeeNo` | string，编辑必填，最多 64 个字符 | 去首尾空白，全局唯一，建档留空时自动生成 |
| `name` | string，必填，最多 128 个字符 | 去首尾空白，不能为空 |
| `managerId` | 正整数，可空 | 直属上级的员工 ID，必须存在且在职，禁止循环汇报 |
| `jobTitle` | string，可空，最多 128 个字符 | 职位 |
| `employmentStatus` | string，可选 | `PENDING` 待入职、`ACTIVE` 在职、`LEFT` 离职 |
| `entryDate` | date，可空 | 入职日期，使用 `YYYY-MM-DD` |
| `phone` | string，可空，最多 32 个字符 | `phone_status=true` 时响应为 null，空值回传保留隐藏号码 |
| `email` | string，可空，最多 254 个字符 | 去首尾空白、转小写，空白转 null。非空时校验邮箱格式且全局唯一，可用于邮箱登录 |

员工详情、新建、更新和调岗共用以下响应结构。列表的 `items` 只包含其中的 `employee` 对象。

```json
{
  "employee": {
    "id": 101, "employeeNo": "E101", "name": "张三", "managerId": 8,
    "jobTitle": "客户经理", "employmentStatus": "ACTIVE", "entryDate": "2026-12-01",
    "phone": null, "email": "zhangsan@example.com"
  },
  "departments": [
    {"departmentId": 11, "departmentName": "业务一部", "primary": true},
    {"departmentId": 12, "departmentName": "业务二部", "primary": false}
  ]
}
```

## 接口明细

### 分页查询员工

`GET /api/org/employees` · 200 · 返回 `{items, total, page, size}`

| 查询参数 | 规则 |
| --- | --- |
| `keyword` | 可选，最多 128 个字符。匹配姓名、工号、邮箱或未隐藏电话，按普通文本处理反斜杠、百分号和下划线 |
| `departmentId` | 可选，正整数。匹配在指定部门主属或兼职的员工，通过 `includeChildren=true` 展开子部门 |
| `status` | 可选，使用员工状态枚举，省略时不限状态 |
| `page`、`size` | 从第 0 页开始，默认每页 20 条，允许 1 至 100 条 |

示例请求为 `GET /api/org/employees?departmentId=11&status=ACTIVE&page=0&size=20`。空结果形如 `{"items":[],"total":0,"page":0,"size":20}`。

查询默认按员工 ID 升序分页。全公司范围可见无部门员工。部门范围通过 `org_employee_department` 匹配至少一条可见任职，并对员工去重。`total` 表示过滤后的员工总数。

**跨部门兼职的边界**　同一条任职须同时命中权限范围和部门筛选。只可见 A 时，按 B 筛选不会返回同时任职于 A、B 的员工。列表只汇总可见任职，账号和角色摘要分别受独立权限控制。其他筛选、排序及响应示例见[员工综合分页查询](employee-management-design.md#01-员工综合分页查询)。

### 查询员工详情

`GET /api/org/employees/{id}` · 200 · 返回员工详情

先按员工可见范围读取档案，再读取主兼职任职。员工不存在或没有可见任职且调用人没有全公司范围时返回 404。存在查看权限但只有局部范围时，仅返回范围内的任职。主部门优先，其余按部门排序值和部门 ID 升序展示。

详情可能仅含兼职记录。**不能把局部可见的任职数组直接作为调岗的全量输入**，否则可能遗漏主部门或其他兼职。

### 新建员工及首次任职

`POST /api/org/employees` · 201 · 返回员工详情，`Location` 指向新员工

请求包含档案字段和可选的 `primaryDepartmentId`、`additionalDepartmentIds`。未传状态时默认为 `PENDING`。

```json
{
  "employeeNo": "E101", "name": "张三", "managerId": 8, "jobTitle": "客户经理",
  "employmentStatus": "ACTIVE", "entryDate": "2026-12-01", "email": "zhangsan@example.com",
  "primaryDepartmentId": 11, "additionalDepartmentIds": [12]
}
```

1. 校验直属上级是否存在，向 `org_employee` 写入档案和创建、更新人。
2. 按最终授权保存任职。普通在职员工必须提供启用的主部门。
3. 任职验证失败时回滚档案。工号或邮箱重复返回 409。未组合开户时，可通过[账号维护](employee-account-api.md#开通或更新登录账号)开通账号。

### 编辑员工及变更在职状态

`PUT /api/org/employees/{id}` · 200 · 返回员工详情

按完整档案提交。省略全部关联字段时保留原关联，变更任职需同时传主部门和兼职数组。省略状态时保留原值，省略直属上级、职位、入职日期、邮箱时会清空对应值。手机号传非空值时覆盖原值，传空时仅保留已隐藏的号码。修改邮箱会改变后续邮箱登录所用的标识。

```json
{
  "employeeNo": "E101", "name": "张三", "managerId": 8, "jobTitle": "客户经理",
  "employmentStatus": "LEFT", "entryDate": "2026-12-01", "phone": null,
  "email": "zhangsan@example.com"
}
```

服务端从新直属上级向上遍历汇报链。遇到本人或重复节点返回 409，找不到上级返回 404。档案更新、主管清理和会话撤销处于同一事务。

| 状态变化 | 校验与副作用 |
| --- | --- |
| 更新后为 `ACTIVE` | 校验主部门和所有任职部门均符合在职规则。无任职的超管可例外 |
| 非在职转为 `ACTIVE` | 额外校验操作者可分配该员工已获授权角色关联的权限点，防止恢复超出操作者权限的身份 |
| `ACTIVE` 转为 `LEFT` 或 `PENDING` | 解除其全部部门主管关系，更新相关部门的修改人和时间，撤销账号全部会话。保留任职、角色分配和飞书绑定 |
| 超管转为非在职 | 若该操作会使系统不再有可登录超管，返回 409 |

### 全量替换主兼职部门

`PUT /api/org/employees/{id}/departments` · 200 · 返回更新后的员工详情

```json
{"primaryDepartmentId":12,"additionalDepartmentIds":[11,13]}
```

`primaryDepartmentId` 为正整数或 null。`additionalDepartmentIds` 为正整数数组，按集合去重，省略、null 或空数组都表示不保留兼职。主部门同时出现在兼职集合时返回 400。

| 员工身份 | 允许的任职 |
| --- | --- |
| 普通在职员工 | 恰好一个主部门，零个或多个兼职部门，所有部门均须启用 |
| 在职超管 | 可以完全无部门。若有任何任职，同样需要启用的主部门 |
| 非在职员工 | 主部门可空。新增任职须指向启用部门，可保留已有任职 |

事务内先校验全部目标，再删除不再保留的任职，将要保留的旧主部门降为兼职。新增记录先按兼职写入，最后提升新主部门。该顺序避免切换主部门时触发 `uq_org_employee_primary_department` 唯一索引。部门不存在返回 404，缺少必需的主部门或选择停用部门返回 409。

最后清理已经失效的 `org_department_manager` 关系。主属变兼职只要仍在该部门任职，就保留主管身份。重复提交同一目标集合得到相同任职，不会自动授予或撤销角色。

## 验收场景

| 场景 | 应核对的结果 |
| --- | --- |
| 新建在职员工时漏传主部门 | 返回 409，按工号查询不到半成品档案 |
| 员工同时任职于两个可见部门 | 分页只出现一次，详情含两个部门 |
| 主管由 11 部门主属转成兼职，再移出 11 部门 | 第一次保留主管身份，第二次解除 |
| 员工离职后再次使用原访问令牌 | 组织接口返回 401，原主管关系已清除，档案仍可查询 |
| 把下属设为本人上级 | 返回 409，原汇报链保持不变 |

实现入口见 [EmployeeController](../src/main/java/com/crm/organization/controller/EmployeeController.java)、[EmployeeRequests](../src/main/java/com/crm/organization/dto/EmployeeRequests.java)、[EmployeeService](../src/main/java/com/crm/organization/service/EmployeeService.java) 和 [EmployeeRepository](../src/main/java/com/crm/organization/repository/EmployeeRepository.java)。
