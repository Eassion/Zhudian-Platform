# CRM 后端接口设计索引

本索引按业务模块收录 75 个接口。点击下方的操作名称可直接查看对应的请求、返回值、处理步骤和失败条件。涉及多表写入、权限变化或并发的接口还列出事务边界与验收场景。

| 模块 | 接口数 | 重点 |
| --- | ---: | --- |
| [页面水印](#页面水印) | 3 | 获取当前员工的页面水印，读取和保存显示配置 |
| [员工管理扩展](employee-management-design.md) | 10 | 另扩展下列模块中的 5 个现有接口，涵盖组合保存、批量变更、当前身份、激活和财务资料 |
| [登录与会话](auth-api.md) | 4 | 登录方式、令牌轮换、重复刷新和退出 |
| [员工档案与任职](employee-api.md) | 5 | 可见范围、汇报链、离职和主兼职切换 |
| [登录账号与飞书](employee-account-api.md) | 5 | 开通、冻结、会话撤销和飞书换绑 |
| [角色与员工授权](role-api.md) | 12 | 角色管理、权限委派、范围计算和超管保护 |
| [部门管理](department-api.md) | 14 | 组织树、排序、主管和需确认的批量操作 |
| [对象管理](../doc/员工列表手机号与对象管理只读查询后端设计.md) | 5 | 超级管理员只读查询对象树、基础信息、字段、业务类型和关联对象 |
| [标准权限组与业务数据](standard-permission-group-design.md) | 17 | 权限组与对象目录 11 个，支出合同与付款申请 6 个 |

## 页面水印

`GET /api/org/page-watermark` 需要已激活员工的 Bearer 令牌，无需员工列表权限。页面根据 `enabled` 决定是否绘制水印。开关和尺寸来自同一条 `security.page_watermark` 配置，姓名和手机号实时读取当前员工档案。手机号隐藏或未填写时返回 `null`。不接受目标员工 ID，不返回其他参数，响应禁止缓存。配置缺失或结构无效时返回 503。

```json
{"enabled":false,"size":"SMALL","name":"张三","phone":null}
```

超级管理员可用 `GET /api/org/page-watermark/config` 读取页面水印配置，用 `PUT /api/org/page-watermark/config` 更新。两个接口均返回 `enabled`、`size` 和字符串类型的 `version`。更新时提交这三个字段，尺寸可选 `SMALL` 或 `LARGE`。例如，`{"enabled":true,"size":"LARGE","version":"1"}`。

更新事务校验超级管理员身份和配置版本，在同一条记录中写入开关、尺寸和修改人，返回递增后的版本。无配置权限返回 403，版本冲突返回 409，配置不可用返回 503。

## 跨模块调用顺序

| 业务目标 | 建议顺序 |
| --- | --- |
| 员工入职并获得访问权限 | [新建档案和任职](employee-api.md#新建员工及首次任职) → [开通账号](employee-account-api.md#开通或更新登录账号) → [授予角色](role-api.md#授予角色及数据范围) → [登录](auth-api.md#账号或邮箱登录) |
| 调岗后检查权限 | [替换任职](employee-api.md#全量替换主兼职部门) → [核对主管](department-api.md#查询现任主管) → [核对原有授权](role-api.md#查询员工角色分配)。调岗不会自动改挂原来的角色授权 |
| 调整部门结构 | [预览](department-api.md#预览操作影响) → 展示影响并明确确认 → 执行对应操作 → 刷新部门、员工和授权数据 |
| 撤销在职超管身份 | [检查其他有效超管](role-api.md#最后一名超管保护) → [安排有效主部门](employee-api.md#全量替换主兼职部门) → [按授权 ID 撤销](role-api.md#撤销一条角色分配) |

[组合保存](employee-management-design.md#03-新建员工及关联信息)可在一次请求内同时完成档案、任职、开户和授权。分开调用时，每个 HTTP 写请求独立提交。跨接口步骤没有统一事务，例如开通账号失败时，已创建的员工档案仍然存在。应先查询已完成步骤，再继续操作。

## 通用约定

- 路径均从服务根目录开始。`{id}` 等路径参数替换为正整数。请求体使用 `application/json`。示例中的 ID、时间和占位符需要换成实际值。默认数据库会话按 UTC 存储时间，`LocalDateTime` 响应不带时区后缀。
- `/api/auth` 下的写请求使用 CSRF 请求头和 Cookie。`/api/org` 下所有请求携带 `Authorization: Bearer <accessToken>`。登录只建立身份，业务权限按当前员工的有效授权动态计算。
- 成功时直接返回对应的对象、数组或数字。204 无响应体。业务异常通常按 Problem Details 返回，客户端优先读取 `detail`，认证失败和安全过滤器响应可能没有 JSON 正文。
- 对照[数据库设计](database-design.md)可查看各表字段和约束。任职、账号、绑定、角色授权均使用员工 ID 作为员工路径参数，撤销授权另外需要授权记录的 ID。

| 状态码 | 典型含义 | 调用方处理 |
| --- | --- | --- |
| 400 | 字段、类型或组合不合法 | 修正请求，检查枚举、必填项和 ID |
| 401 | 登录失败、访问令牌无效或会话无法续期 | 组织请求可合并并发续期。刷新失败时重新登录 |
| 403 | 业务权限不足或认证写请求缺失有效 CSRF 信息 | 按接口核对权限或 CSRF，不反复刷新访问令牌 |
| 404 | 记录不存在、未绑定或超出可见范围 | 刷新当前资源，结合接口语义处理 |
| 409 | 状态、唯一性、引用或并发冲突 | 先读取最新状态。需要确认的部门操作应重新预览 |

## 组织写事务

[OrganizationWrites](../src/main/java/com/crm/organization/service/OrganizationWrites.java) 在开启写事务前获取进程内公平锁，在事务提交或回滚后释放。获取这把锁最多等待 5 秒，超时或被中断时返回 409。组织写事务使用 `READ_COMMITTED` 隔离级别，数据库行锁的等待时间由数据库配置控制。

涉及身份和组织关系的 `runIdentityChange` 还会先锁定启用的内置超管角色记录，随后校验操作者、当前数据和业务条件，使使用该方法的多实例写入串行执行。新建自定义角色使用普通 `run`。登录和续期有单独的事务与行锁，详见[登录与会话](auth-api.md)。

## 按路径查找

### 登录与会话

| 请求 | 设计小节 |
| --- | --- |
| `GET /api/auth/csrf` | [获取防伪令牌](auth-api.md#获取防伪令牌) |
| `POST /api/auth/login` | [账号或邮箱登录](auth-api.md#账号或邮箱登录) |
| `POST /api/auth/refresh` | [轮换双令牌](auth-api.md#轮换双令牌) |
| `POST /api/auth/logout` | [退出当前会话](auth-api.md#退出当前会话) |

### 对象管理

[对象查询参数、返回值和访问范围](../doc/员工列表手机号与对象管理只读查询后端设计.md#三对象管理接口)

| 请求 | 用途 |
| --- | --- |
| `GET /api/org/objects` | 搜索、排序并展开主子对象 |
| `GET /api/org/objects/{code}` | 基础信息 |
| `GET /api/org/objects/{code}/fields` | 字段列表 |
| `GET /api/org/objects/{code}/business-types` | 业务类型 |
| `GET /api/org/objects/{code}/relations` | 上下游关联和删除规则 |

### 员工档案与任职

| 请求 | 设计小节 |
| --- | --- |
| `GET /api/org/employees` | [分页查询员工](employee-api.md#分页查询员工) |
| `GET /api/org/employees/{id}` | [查询员工详情](employee-api.md#查询员工详情) |
| `POST /api/org/employees` | [新建员工及首次任职](employee-api.md#新建员工及首次任职) |
| `PUT /api/org/employees/{id}` | [编辑员工及变更在职状态](employee-api.md#编辑员工及变更在职状态) |
| `PUT /api/org/employees/{id}/departments` | [全量替换主兼职部门](employee-api.md#全量替换主兼职部门) |

### 登录账号与飞书

| 请求 | 设计小节 |
| --- | --- |
| `GET /api/org/employees/{id}/account` | [查询登录账号](employee-account-api.md#查询登录账号) |
| `PUT /api/org/employees/{id}/account` | [开通或更新登录账号](employee-account-api.md#开通或更新登录账号) |
| `GET /api/org/employees/{id}/feishu-account` | [查询飞书绑定](employee-account-api.md#查询飞书绑定) |
| `PUT /api/org/employees/{id}/feishu-account` | [绑定或更换飞书账号](employee-account-api.md#绑定或更换飞书账号) |
| `DELETE /api/org/employees/{id}/feishu-account` | [解除飞书绑定](employee-account-api.md#解除飞书绑定) |

### 角色与员工授权

| 请求 | 设计小节 |
| --- | --- |
| `GET /api/org/permissions` | [查询权限点](role-api.md#查询权限点) |
| `GET /api/org/roles` | [查询角色列表](role-api.md#查询角色列表) |
| `GET /api/org/roles/{id}` | [查询角色详情](role-api.md#查询角色详情) |
| `GET /api/org/roles/suggested-code` | [获取建议编码](role-api.md#获取建议编码) |
| `GET /api/org/roles/business-options` | [查询关联业务](role-api.md#查询关联业务) |
| `POST /api/org/roles` | [新建或复制角色](role-api.md#新建自定义角色) |
| `PATCH /api/org/roles/{id}` | [编辑基本信息](role-api.md#编辑基本信息) |
| `DELETE /api/org/roles/{id}` | [删除角色](role-api.md#删除角色) |
| `PUT /api/org/roles/{id}` | [编辑或停用自定义角色](role-api.md#编辑或停用自定义角色) |
| `GET /api/org/employees/{id}/roles` | [查询员工角色分配](role-api.md#查询员工角色分配) |
| `POST /api/org/employees/{id}/roles` | [授予角色及数据范围](role-api.md#授予角色及数据范围) |
| `DELETE /api/org/employees/{id}/roles/{grantId}` | [撤销一条角色分配](role-api.md#撤销一条角色分配) |

### 部门管理

| 请求 | 设计小节 |
| --- | --- |
| `GET /api/org/departments/tree` | [查询可见部门树](department-api.md#查询可见部门树) |
| `GET /api/org/departments` | [筛选部门列表](department-api.md#筛选部门列表) |
| `GET /api/org/departments/{id}` | [查询部门详情](department-api.md#查询部门详情) |
| `POST /api/org/departments` | [新建部门](department-api.md#新建部门) |
| `PUT /api/org/departments/{id}` | [编辑部门或重新启用](department-api.md#编辑部门或重新启用) |
| `PUT /api/org/departments/order` | [保存多组同级顺序](department-api.md#保存多组同级顺序) |
| `GET /api/org/departments/{id}/managers` | [查询现任主管](department-api.md#查询现任主管) |
| `GET /api/org/departments/{id}/manager-candidates` | [搜索主管候选人](department-api.md#搜索主管候选人) |
| `PUT /api/org/departments/{id}/managers` | [替换或清空主管](department-api.md#替换或清空主管) |
| `POST /api/org/departments/{id}/preview` | [预览操作影响](department-api.md#预览操作影响) |
| `POST /api/org/departments/{id}/merge` | [合并部门](department-api.md#合并部门) |
| `POST /api/org/departments/{id}/disable` | [级联停用部门](department-api.md#级联停用部门) |
| `POST /api/org/departments/{id}/copy` | [复制部门结构](department-api.md#复制部门结构) |
| `DELETE /api/org/departments/{id}` | [删除叶子部门](department-api.md#删除叶子部门) |

## 对照实现

[认证控制器](../src/main/java/com/crm/auth/AuthController.java)和[组织控制器](../src/main/java/com/crm/organization/controller)定义路由。请求字段校验见[组织请求模型](../src/main/java/com/crm/organization/dto)，表约束见[建表脚本](../src/main/resources/db/migration)。现有[部门联调脚本](../tests/departments.py)和[超管联调脚本](../tests/super_admin.py)可用于核对部分验收场景，运行方法见[项目说明](../README.md)。
