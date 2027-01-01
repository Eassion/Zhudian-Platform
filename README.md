# CRM 后端

单企业 CRM 的组织架构模块使用 Java 21、Spring Boot 4.0.7、MyBatis-Plus 3.5.18.1、Maven 和 MySQL 8.4。

通过[接口设计索引](docs/api-design.md)可按请求路径查阅登录、员工、账号与飞书、角色授权和部门管理的设计说明、请求示例与验收场景。

启动后可在 [标准权限组](http://127.0.0.1:8080/permission-groups.html) 使用超级管理员账号为员工、部门和标准角色配置对象操作及数据范围。页面由后端直接提供。当前接入支出合同查看和编辑、付款申请列表查看，详见[业务对象与预置权限组实施设计](doc/业务对象与预置权限组实施设计.md)。V9 以前的写入示例需要补齐对象清单及目录版本。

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
│       ├── repository/        MyBatis-Plus 条件查询、分页和写入，JdbcClient 批量处理部门关联
│       ├── mapper/            BaseMapper 及连表查询支持
│       ├── entity/            MyBatis-Plus 实体与 MySQL 表映射
│       ├── dto/               接口请求模型
│       ├── model/             部门、员工、角色等数据模型
│       └── vo/                部门树、员工详情和角色详情响应
└── resources/
    ├── static/                标准权限组管理页
    ├── db/migration/          Flyway 版本化 SQL
    └── application.yml        应用配置
```

## 启动

先创建空的 MySQL 数据库，配置连接并启动后端。Flyway 自动执行 [迁移脚本](src/main/resources/db/migration)，创建表、视图、触发器、11 个权限点和内置角色 `ORG_ADMIN`。迁移账号需要相应 DDL 和数据读写权限。已有数据且未接入 Flyway 的库，请先按[首次接管说明](ops/README.md#首次接管已有数据库)处理。另见[组织架构表设计](docs/database-design.md)和 [V3 业务表索引](docs/business-tables.md)。

已发布的脚本保持不变。[V6](src/main/java/db/migration/V6__standard_object_permissions.java) 在执行[权限组升级脚本](src/main/resources/db/standard_object_permissions.sql)前检查角色与操作引用。V7 至 V9 增加图标、预置组和操作目录。后续变更从 `V10__描述.sql` 开始递增，与对应代码一起提交。启动时 Flyway 校验历史记录并执行待处理的迁移。可用 `SELECT version, type, success FROM flyway_schema_history ORDER BY installed_rank;` 核对结果。

```sh
export CRM_DB_URL='jdbc:mysql://127.0.0.1:3306/crm?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true'
export CRM_DB_USER='crm'
export CRM_DB_PASSWORD='<数据库密码>'
./mvnw spring-boot:run
```

服务默认监听 `127.0.0.1:8080`，可由 `CRM_SERVER_ADDRESS` 和 `CRM_SERVER_PORT` 配置。登录身份、账号状态和角色权限均取自 MySQL。组织架构写入使用进程内锁，账号、任职与授权变更还在事务中锁定超管角色，以串行检查最后一名有效超管。

### 新员工默认密码

首次迁移后、直接开户前，用下列参数化 SQL 设置默认密码。第一个参数绑定密码，第二个参数绑定当前版本（初始为 1）。更新应影响一行，若为零行则重新确认版本。

```sql
UPDATE sys_config
SET config_value = JSON_QUOTE(?), version = version + 1
WHERE config_key = 'security.default_password' AND version = ?;
```

密码至少 6 个字符，UTF-8 最多 72 字节。未注入时初值为 JSON `null`。配置缺失或无效时直接开户返回 503，组合建档一并回滚。单独建档和系统管理员初始化不需要此配置。

该配置以明文 JSON 字符串保存，应限制数据库及备份的读取权限，避免将密码写入脚本、日志和命令历史。每次直接开户重新读取并独立生成 BCrypt 哈希，创建响应不返回密码。配置变更只影响后续开户。知道共享密码的人可能抢先激活其他待激活账号，需控制分发范围。

## 首次登录

首次启动时，若账号表和员工表均为空，服务会在同一事务中创建登录名 `admin`、员工 `EMP00001`（系统管理员）及全公司范围的超管授权。主部门和兼职部门均为空。再次启动不会重置密码、补发授权或将同名账号提升为超管。

- 可在首次启动前通过环境变量 `CRM_INITIAL_ADMIN_PASSWORD` 提供初始密码，至少 6 个字符，UTF-8 编码最多 72 字节。初始化成功后可移除该变量。
- 未设置时，服务生成随机密码，保存到运行用户的 `~/.crm/initial-admin-*.txt`，文件权限为 `0600`。启动日志仅提示文件路径。在不支持 POSIX 权限或用户目录不可写的环境中，请使用环境变量。
- 选择账号登录。首次登录后通过 `PUT /api/org/employees/{id}/account` 设置新密码，保留 `loginName` 和 `ACTIVE` 状态。改密会撤销原会话，确认新密码可用后删除初始密码文件。

### 超管规则

超级管理员身份要求在职员工、有密码的启用账号，以及启用的内置 `ORG_ADMIN` 角色和 `COMPANY` 授权。登录名不参与角色判定。超管拥有所有业务权限及全部数据范围，角色详情动态返回全部已登记权限点，无需逐条绑定。身份验证、输入校验和数据完整性约束仍然生效。

只有超管能授予或撤销内置角色、维护超管的员工资料和任职、绑定其飞书账号。给在职员工授予超管后，可用 `{"primaryDepartmentId":null,"additionalDepartmentIds":[]}` 清空任职。撤销在职超管前须先安排有效主部门。冻结、停用、离职或撤权若会导致没有可登录的超管，接口返回 409。

运行 `./mvnw verify` 后可用 `python3 -B tests/super_admin.py` 验证旧库升级、超管权限和业务表关系，用 `python3 -B tests/employees.py` 验证员工管理及首次改密，用 `python3 -B tests/objects.py` 验证[对象管理只读查询](doc/员工列表手机号与对象管理只读查询后端设计.md)，用 `python3 -B tests/departments.py` 验证部门管理、事务回滚和跨实例确认，用 `python3 -B tests/permission_groups.py` 验证标准授权和业务数据范围，用 `python3 -B tests/roles.py` 验证[角色管理](docs/role-api.md)、并发版本检查及引用保护。测试在本机 MySQL 3306 创建并清理独立临时库，使用 `CRM_DB_USER` 和 `CRM_DB_PASSWORD`，需要建库权限。

## 登录与续期

| 接口 | 用途 |
| --- | --- |
| `GET /api/auth/csrf` | 返回 CSRF 请求头名称与值，并设置 CSRF Cookie |
| `POST /api/auth/login` | 接收登录方式、账号、邮箱或手机号及密码，返回 `accessToken`、`username`、`sessionId` 和 `activationRequired`，并设置刷新 Cookie |
| `GET /api/auth/me` | 通过 Bearer 令牌查询本人身份、角色和有效权限范围 |
| `POST /api/auth/first-login` | 待激活员工使用受限会话修改初始密码，成功返回 204 |
| `POST /api/auth/refresh` | 使用刷新 Cookie 续期，返回新的 Access Token，并轮换 Refresh Token |
| `POST /api/auth/logout` | 撤销当前会话并清除刷新 Cookie，返回 204 |

登录请求可选传 `clientId`（最多 255 个字符）。账号表记录最近成功登录的方式和本次终端 ID，未传终端 ID 则记为空。失败和刷新不会覆盖这两个值。

登录页仅有账号和邮箱两个选项。账号框接受登录名或已登记的手机号，分别传 `ACCOUNT` 或 `PHONE`。邮箱登录传 `EMAIL`。首次登录改密流程见[认证说明](docs/auth-api.md)。

| Tab | POST /api/auth/login 请求体 |
| --- | --- |
| 账号 | `{"loginType":"ACCOUNT","username":"zhangsan","password":"<密码>"}` |
| 邮箱 | `{"loginType":"EMAIL","username":"zhangsan@example.com","password":"<密码>"}` |
| 手机号 | `{"loginType":"PHONE","username":"13800000000","password":"<密码>"}` |

四个认证写接口都需携带 CSRF Cookie 和 `/api/auth/csrf` 返回的请求头。Access Token 有效期为 15 分钟。Refresh Token 仅通过 HttpOnly、SameSite=Strict 的 Cookie 传输，刷新会话自登录起最多 7 天。服务端只保存令牌的哈希，检测到已使用的 Refresh Token 再次提交时会撤销该会话。

生产环境使用同源 HTTPS，反向代理转发 `/api/auth/` 和 `/api/org/`。如果 HTTPS 由反向代理终止，应配置 `SERVER_FORWARD_HEADERS_STRATEGY=framework`，并由代理覆盖受信的转发头，使后端正确设置 Secure Cookie。

## 组织接口

以下接口前缀为 `/api/org`。读写均发送 `Authorization: Bearer <accessToken>`。收到 401 时先尝试刷新，再使用新的 Access Token 重试。403 表示当前账号缺少操作权限。

部门管理详见[需求文档](docs/department-management.md)和[接口与调用示例](docs/department-api.md)。停用和删除都需预览确认。多实例部署时各实例设置相同的 `CRM_DEPARTMENT_CONFIRMATION_KEY`（至少 32 字节的随机密钥），以便跨实例验证确认凭据。

| 接口 | 用途 |
| --- | --- |
| `GET /departments/tree` | 部门树，`includeDisabled=true` 可包含已停用部门 |
| `GET /departments`、`GET /departments/{id}` | 按名称或编号、状态、部门及下级筛选，查看详情、主管及审计信息 |
| `POST /departments`、`PUT /departments/{id}` | 新建时自动编号，编辑资料、调整上级或重新启用 |
| `PUT /departments/order` | 按上级分组，一次保存多组同级顺序 |
| `GET /departments/{id}/manager-candidates` | 按姓名或工号查询可选主管 |
| `GET /departments/{id}/managers`、`PUT /departments/{id}/managers` | 查询、更换或清空部门主管 |
| `POST /departments/{id}/preview` | 预览合并、停用、复制或删除的影响，返回冲突与确认凭据 |
| `POST /departments/{id}/merge`、`/disable`、`/copy` | 提交目标和确认凭据后合并、级联停用或复制 |
| `DELETE /departments/{id}` | 用 `X-Department-Confirmation` 请求头确认删除，成功返回 204。存在子部门（含停用）、员工任职、所属角色或部门授权时返回 409 |
| `GET /page-watermark` | 查询当前登录员工的[页面水印](docs/api-design.md#页面水印) |
| `GET /page-watermark/config`、`PUT /page-watermark/config` | 超级管理员读取和保存页面水印配置 |
| `GET /employees`、`GET /employees/{id}` | 员工分页查询和详情，列表支持 `keyword`、`departmentId`、`status`、`page`、`size` |
| `POST /employees`、`PUT /employees/{id}` | 建档和编辑资料、直属上级与在职状态。可同时设置任职、账号及角色授权 |
| `PUT /employees/{id}/departments` | 设置主部门和兼职部门 |
| `GET /employees/{id}/account`、`PUT /employees/{id}/account` | 通过 `org.account.read` 查看账号，通过 `org.account.manage` 开通和维护账号 |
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

首次直接开户由服务端读取默认密码，禁止提交密码。编辑账号时省略 `password` 可保留原密码。

```json
{"loginName":"zhangsan","status":"ACTIVE"}
```

绑定或换绑飞书账号时，提交企业租户标识和飞书通讯录成员 ID。每位员工最多绑定一个账号，同一租户下的同一个成员已绑定其他员工时返回 409。相同绑定可重复提交，绑定时间保持原值。

```json
{"tenantKey":"<飞书租户标识>","userId":"<飞书通讯录 user_id>"}
```

接口保存绑定关系，由调用方提供已确认的飞书标识。查询返回 `employeeId`、`tenantKey`、`userId` 和 `boundAt`（UTC）。解绑成功返回 204。

列表的 `page` 从 0 开始，`size` 上限为 100。更新部门和员工资料时，提交完整的资料字段。可空字段传 `null` 表示清除，状态省略时保留原值。已设为隐藏的手机号查询时返回 `null`，回传空值保留原号码。普通在职员工必须有一个主部门。部门树、汇报链、权限分配和管理员有效性检查均由服务端执行。

## 自动部署

推送到 main 后，GitHub Actions 自动构建、运行三组集成测试并发布后端。配置、健康检查与回退步骤见[部署说明](ops/README.md)。
