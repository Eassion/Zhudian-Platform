# 员工登录账号与飞书绑定接口设计

[接口设计索引](api-design.md) · [员工档案与任职](employee-api.md) · [登录与会话](auth-api.md)

下列路径中的 `{id}` 都是员工 ID。登录账号负责 CRM 身份认证，飞书绑定用于定位外部通讯录成员。两者可以独立维护，绑定飞书不会开通登录账号或授予角色。

| 数据 | 关联方式 | 可见范围 |
| --- | --- | --- |
| CRM 账号 | `org_employee.account_id → iam_account.id`，一个账号最多对应一名员工 | 查询和写入分别受全公司账号读、写权限控制 |
| 飞书绑定 | `org_employee_feishu_account.employee_id` 为主键，`(tenant_key, user_id)` 唯一 | 读跟随员工可见范围，写要求全公司员工维护权限 |

## 登录账号

### 查询登录账号

`GET /api/org/employees/{id}/account` · `org.account.read` · 200

先验证操作者的账号读取权限，再检查员工是否存在，通过 `account_id` 查询登录账号。缺少权限返回 403，员工不存在或尚未开通账号返回 404。响应的 `id` 是账号 ID，不应代入本组接口的员工路径。密码及其哈希均不会返回。

```json
{"id":57,"loginName":"zhangsan","status":"ACTIVE"}
```

### 开通或更新登录账号

`PUT /api/org/employees/{id}/account` · `org.account.manage` · 新建和修改均返回 200，响应同查询

| 字段 | 规则 |
| --- | --- |
| `loginMethod` | 可选，ACCOUNT、EMAIL 或 PHONE，修改时未传保留原方式 |
| `loginName` | 必填字符串，非空白，最多 128 个字符，去首尾空白后全局唯一 |
| `status` | 必填。`PENDING` 待激活、`ACTIVE` 启用、`FROZEN` 冻结、`DISABLED` 停用 |
| `password` | 首次开通必填，更新时省略或传 null 表示保留。提供时须非空白，至少 12 个字符，UTF-8 不超过 72 字节 |

开通示例

```json
{"loginName":"zhangsan","password":"<由管理员设置的初始密码>","status":"ACTIVE"}
```

冻结示例

```json
{"loginName":"zhangsan","status":"FROZEN"}
```

1. 在组织写事务内检查管理权限、委派资格和密码规则。仅超管可维护其他超管。
2. 校验操作者和目标员工，按员工查找现有账号。无账号时创建 `iam_account`，把 ID 写回 `org_employee.account_id` 并记录操作人。两步一起提交。
3. 有账号时更新登录名和状态，按需更新密码哈希。启用账号必须有密码。切换到非启用状态前校验[最后一名超管保护](role-api.md#最后一名超管保护)。
4. 修改登录名、登录方式、改变状态或显式提交新密码都会删除该账号的全部 `iam_session`，级联删除令牌。提交相同名称、相同状态且不传密码时保留会话。若超管修改的是自己的密码，下一次请求需要重新登录。

首次直接开户未传密码或密码不合规返回 400。新员工开户时即使请求 `ACTIVE`，也先返回 `PENDING`，由员工[首次登录改密](auth-api.md#新员工首次登录)后启用。通过[邀请](employee-management-design.md#12-发送或重发激活邀请)开户的员工须自行激活，尝试直接启用或设密返回 409。员工不存在返回 404。重名、最后一名可登录超管被停用或冻结返回 409，原账号和会话保持不变。账号启用后仍须员工在职才能登录。邮箱由[员工档案](employee-api.md#编辑员工及变更在职状态)维护。

## 飞书身份

飞书标识由调用方提供。服务端保存单个应用使用的租户与用户标识。现有实现没有发起飞书接口调用，也没有校验外部成员是否存在。

### 查询飞书绑定

`GET /api/org/employees/{id}/feishu-account` · `org.employee.read` · 200

按当前员工数据范围验证目标可见性后，按员工 ID 查询绑定。没有查看权限返回 403。员工不存在、不可见或尚未绑定时返回 404。`boundAt` 由数据库维护，使用项目默认的 UTC 时间约定。

```json
{"employeeId":101,"tenantKey":"tenant-demo","userId":"u-101","boundAt":"2026-12-01T09:30:00"}
```

### 绑定或更换飞书账号

`PUT /api/org/employees/{id}/feishu-account` · 全公司 `org.employee.manage` · 200，响应同查询

```json
{"tenantKey":"tenant-demo","userId":"u-101"}
```

两个字段均为必填、非空白字符串，分别不超过 128 个字符。写入前去首尾空白，比较区分大小写。不同租户可以各自使用相同的 `userId`。

1. 进入组织写事务后校验权限。目标员工持有超管授权时，操作者也必须是超管。使用 `SELECT ... FOR UPDATE` 锁定员工记录，找不到员工返回 404。
2. 以员工 ID 查找绑定。首次插入，已有则更新。重新读取记录并返回数据库产生的 `boundAt`。
3. 若其他员工已使用相同的租户与用户组合，唯一约束触发 409。换绑失败时保留旧绑定。相同员工重复提交相同标识时只保留一条记录，绑定时间不变。任一标识实际变化时由数据库刷新时间。

### 解除飞书绑定

`DELETE /api/org/employees/{id}/feishu-account` · 全公司 `org.employee.manage` · 204，无响应体

无需请求体。与绑定共用目标超管保护和员工行锁。只按员工 ID 删除飞书关系。员工存在但尚未绑定时重复调用仍返回 204。员工不存在返回 404。解绑不删除员工、登录账号、任职或会话。释放的飞书标识可供另一名员工绑定。

## 并发与验收

| 场景 | 预期结果 |
| --- | --- |
| 两个超管尝试同时冻结对方，系统只有这两个有效超管 | 同一内置角色记录上的事务锁使校验串行，最终仍有一名可登录超管 |
| 同一员工从 A 换绑到已被其他员工使用的 B | 返回 409，查询仍得到 A |
| 两名员工同时首次绑定同一个飞书身份 | 只有一次成功，另一请求返回 409 |
| 同一员工连续提交不同飞书身份 | 两次写入串行处理，最终采用最后一次成功写入的值 |
| 冻结账号后重新启用 | 旧会话仍然失效，需重新登录。飞书绑定保持不变 |

实现入口见 [EmployeeService](../src/main/java/com/crm/organization/service/EmployeeService.java)、[AccountRepository](../src/main/java/com/crm/organization/repository/AccountRepository.java)、[EmployeeRepository](../src/main/java/com/crm/organization/repository/EmployeeRepository.java)、[PasswordPolicy](../src/main/java/com/crm/common/security/PasswordPolicy.java) 和 [表结构](../organization-schema.sql)。
