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

服务默认监听 `127.0.0.1:8080`，可由 `CRM_SERVER_ADDRESS` 和 `CRM_SERVER_PORT` 配置。API 使用 HTTP Basic，登录身份、账号状态和角色权限均取自 MySQL。组织架构写锁的范围是单个后端实例。

已有 CRM 数据库升级时，在该库执行一次 `migrations/001-employee-feishu-account.sql`。新库直接使用 `organization-schema.sql` 初始化。

## 调用接口

接口前缀为 `/api/org`。查询使用 HTTP Basic。写操作还需先请求 `GET /api/org/csrf`，保存会话 Cookie，并在写请求中发送返回的 `headerName` 和 `token`。例如下面的命令会依次获取 CSRF token、查看部门树和创建华东销售部。示例需要 `jq`。

```sh
crm_api=http://127.0.0.1:8080/api/org
crm_login='<数据库中已有的 CRM 登录名>'
crm_cookie=$(mktemp)

crm_csrf=$(curl -fsS -u "$crm_login" -c "$crm_cookie" "$crm_api/csrf")
crm_header=$(printf '%s' "$crm_csrf" | jq -r '.headerName + ": " + .token')

curl -fsS -u "$crm_login" "$crm_api/departments/tree"
curl -fsS -u "$crm_login" -b "$crm_cookie" -H "$crm_header" \
  -H 'Content-Type: application/json' -d '{"code":"EAST_SALES","name":"华东销售部","parentId":1}' \
  "$crm_api/departments"

rm -f "$crm_cookie"
```

用部门树里的实际 ID 替换示例的 `parentId`。顶层部门的 `parentId` 为 `null`。

| 接口 | 用途 |
| --- | --- |
| `GET /departments/tree` | 部门树，`includeDisabled=true` 可包含已停用部门 |
| `GET /departments/{id}` | 部门详情 |
| `POST /departments`、`PUT /departments/{id}` | 新建部门，修改上级、名称、排序及启用状态 |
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
