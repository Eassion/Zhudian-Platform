# CRM 后端

单企业 CRM 的组织架构模块使用 Java 21、Spring Boot 4.0.7、MyBatis-Plus 3.5.18.1、Maven 和 MySQL 8.4。

## 目录结构

```text
src/main/
├── java/com/crm/
│   ├── CrmApplication.java    Spring Boot 启动入口
│   ├── config/                应用安全配置
│   ├── common/                公共异常、密码校验和分页结构
│   └── organization/
│       ├── controller/        部门、员工、角色 HTTP 接口和参数校验
│       ├── service/           组织业务规则、权限校验、写入事务和进程内锁
│       ├── repository/        MyBatis-Plus 条件查询、分页和写入
│       ├── mapper/            BaseMapper 及连表查询支持
│       ├── entity/            MyBatis-Plus 实体与 MySQL 表映射
│       ├── dto/               接口请求模型
│       ├── model/             部门、员工、角色等数据模型
│       └── vo/                部门树、员工详情和角色详情响应
└── resources/
    └── application.yml        应用配置
```

## 启动

运行 `./mvnw spring-boot:run` 启动 HTTP 服务。首次调用需要访问数据库的接口时，后端按 `spring.datasource` 连接 MySQL。组织架构表结构见 `organization-schema.sql`。

```sh
export CRM_DB_URL='jdbc:mysql://127.0.0.1:3306/crm?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true'
export CRM_DB_USER='crm'
export CRM_DB_PASSWORD='<数据库密码>'
./mvnw spring-boot:run
```

服务默认监听 `127.0.0.1:8080`，可由 `CRM_SERVER_ADDRESS` 和 `CRM_SERVER_PORT` 配置。登录身份、账号状态和角色权限均取自 MySQL。组织架构写锁的范围是单个后端实例。

已有 CRM 数据库按顺序执行 [migrations](migrations/) 中尚未应用的 SQL。双 Token 登录需要 `002-token-sessions.sql`。邮箱登录需先运行 `003-employee-email-login.sql` 中的重复邮箱查询，处理冲突后再执行更新和建索引语句。员工邮箱去除首尾空格并转小写，允许多人留空。新库直接使用 `organization-schema.sql` 初始化。

## 登录与续期

| 接口 | 用途 |
| --- | --- |
| `GET /api/auth/csrf` | 返回 CSRF 请求头名称与值，并设置 CSRF Cookie |
| `POST /api/auth/login` | 接收登录方式、账号或邮箱及密码，返回 `accessToken`、`username` 和 `sessionId`，并设置刷新 Cookie |
| `POST /api/auth/refresh` | 使用刷新 Cookie 续期，返回新的 Access Token，并轮换 Refresh Token |
| `POST /api/auth/logout` | 撤销当前会话并清除刷新 Cookie，返回 204 |

登录页按所选 Tab 提交 `loginType`，两个 Tab 共用 `username` 字段和同一账号密码。省略 `loginType` 时按 `ACCOUNT` 登录。两种方式各自独立匹配，返回的 `username` 始终是账号登录名。

| Tab | POST /api/auth/login 请求体 |
| --- | --- |
| 账号 | `{"loginType":"ACCOUNT","username":"zhangsan","password":"<密码>"}` |
| 邮箱 | `{"loginType":"EMAIL","username":"zhangsan@example.com","password":"<密码>"}` |

三个认证写接口都需携带 CSRF Cookie 和 `/api/auth/csrf` 返回的请求头。Access Token 有效期为 15 分钟。Refresh Token 仅通过 HttpOnly、SameSite=Strict 的 Cookie 传输，刷新会话自登录起最多 7 天。服务端只保存令牌的哈希，检测到已使用的 Refresh Token 再次提交时会撤销该会话。

生产环境使用同源 HTTPS，反向代理转发 `/api/auth/` 和 `/api/org/`。如果 HTTPS 由反向代理终止，应配置 `SERVER_FORWARD_HEADERS_STRATEGY=framework`，并由代理覆盖受信的转发头，使后端正确设置 Secure Cookie。

## 组织接口

以下接口前缀为 `/api/org`。读写均发送 `Authorization: Bearer <accessToken>`。收到 401 时先尝试刷新，再使用新的 Access Token 重试。403 表示当前账号缺少操作权限。

| 接口 | 用途 |
| --- | --- |
| `GET /departments/tree` | 部门树，`includeDisabled=true` 可包含已停用部门 |
| `GET /departments/{id}` | 部门详情 |
| `POST /departments`、`PUT /departments/{id}` | 新建部门，修改上级、名称、排序及启用状态 |
| `DELETE /departments/{id}` | 删除部门，成功返回 204。存在子部门（含停用）、员工任职或角色授权时返回 409，部门不存在时返回 404 |
| `GET /employees`、`GET /employees/{id}` | 员工分页查询和详情，列表支持 `keyword`、`departmentId`、`status`、`page`、`size` |
| `POST /employees`、`PUT /employees/{id}` | 建档和编辑资料、直属上级与在职状态。新建时可同时设置任职 |
| `PUT /employees/{id}/departments` | 设置主部门和兼职部门 |
| `GET /employees/{id}/account`、`PUT /employees/{id}/account` | 组织管理员查看、开通和维护账号 |
| `GET /employees/{id}/feishu-account` | 按员工可见范围查看飞书账号绑定，未绑定返回 404 |
| `PUT /employees/{id}/feishu-account`、`DELETE /employees/{id}/feishu-account` | 使用全公司员工维护权限绑定、换绑或解绑飞书账号 |
| `GET /roles`、`GET /roles/{id}` | 角色列表和角色权限详情 |
| `POST /roles`、`PUT /roles/{id}` | 创建、编辑、启停自定义角色和配置权限 |
| `GET /permissions` | 查看可分配的权限点 |
| `GET /employees/{id}/roles`、`POST /employees/{id}/roles` | 查询和分配员工角色 |
| `DELETE /employees/{id}/roles/{grantId}` | 撤销一条角色分配 |

### 写请求示例

新建在职员工时，同时指定主部门。直属上级用员工 ID 表示。

```json
{"employeeNo":"E001","name":"张三","managerId":1,"employmentStatus":"ACTIVE","primaryDepartmentId":2,"additionalDepartmentIds":[3]}
```

调岗请求完整提交目标主部门和兼职部门。空兼职列表用 `[]` 表示。

```json
{"primaryDepartmentId":3,"additionalDepartmentIds":[2]}
```

创建自定义角色时，提交完整权限编码列表。更新角色时使用原角色编码，可通过 `enabled` 启停。

```json
{"code":"SALES_LEAD","name":"销售主管","permissionCodes":["org.department.read","org.employee.read"]}
```

给员工分配角色时，使用 `COMPANY`、`DEPARTMENT` 或 `DEPARTMENT_TREE`。全公司范围省略 `departmentId`。

```json
{"roleId":2,"scopeType":"DEPARTMENT_TREE","departmentId":2}
```

开通账号需要密码。编辑账号时省略 `password` 可保留原密码。

```json
{"loginName":"zhangsan","password":"<设定员工密码>","status":"ACTIVE"}
```

绑定或换绑飞书账号时，提交企业租户标识和飞书通讯录成员 ID。每位员工最多绑定一个账号，同一租户下的同一个成员已绑定其他员工时返回 409。相同绑定可重复提交，绑定时间保持原值。

```json
{"tenantKey":"<飞书租户标识>","userId":"<飞书通讯录 user_id>"}
```

接口保存绑定关系，由调用方提供已确认的飞书标识。查询返回 `employeeId`、`tenantKey`、`userId` 和 `boundAt`（UTC）。解绑成功返回 204。

列表的 `page` 从 0 开始，`size` 上限为 100。更新部门和员工资料时，提交完整的资料字段。可空字段传 `null` 表示清除，状态省略时保留原值。在职员工必须有一个主部门。部门树、汇报链、权限分配和管理员有效性检查均由服务端执行。
