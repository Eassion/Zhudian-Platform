# CRM 数据库表设计

业务对象的标准授权方案见[标准权限组数据库设计](business-permissions.md)。Flyway V4 初始化对象目录和标准权限组，V6 新增操作目录和已选对象表。

依据 [MySQL 8.4 业务表迁移脚本](../src/main/resources/db/migration) 整理，本文涵盖组织与系统模块的 19 张表的 145 个字段，以及 1 个视图的 3 个输出字段。V3 新增的 170 张表另见[业务表索引](business-tables.md)。

[系统参数](#系统参数) · [账号与登录](#账号与登录) · [部门与任职](#部门与任职) · [员工与关联资料](#员工与关联资料) · [角色与权限](#角色与权限) · [部门层级视图](#部门层级视图)

每张表的字段按建表脚本中的列顺序排列。`DATETIME(6)` 按 UTC 保存，精度为微秒。`BOOLEAN` 在 MySQL 中对应 `TINYINT(1)`。“可空”按数据库定义填写。“—”表示没有默认值，生成列由数据库计算。

## 系统参数

### `sys_config` 系统参数配置表

内置两条后端专用参数。`security.page_watermark` 保存 `{"enabled":false,"size":"SMALL"}`，修改时一起保存开关和尺寸、校验同一个版本号。`security.default_password` 保存[新员工默认密码](../README.md#新员工默认密码)，未配置时为 JSON `null`，禁止设为可见。

| 字段 | 类型 | 可空 | 默认值或生成方式 | 字段说明 |
| --- | --- | :---: | --- | --- |
| `id` | BIGINT | 否 | 自增 | 主键 |
| `category` | VARCHAR(64) | 否 | — | 参数分组，有索引 |
| `config_name` | VARCHAR(128) | 否 | — | 参数名称 |
| `config_key` | VARCHAR(128) | 否 | — | 唯一参数键 |
| `config_value` | JSON | 否 | — | 参数值 |
| `config_type` | VARCHAR(16) | 否 | SYSTEM | SYSTEM 禁止删除、改键和转为 CUSTOM，CUSTOM 为自定义 |
| `visible` | BOOLEAN | 否 | FALSE | 是否允许前端按键读取 |
| `description` | VARCHAR(500) | 是 | NULL | 参数说明 |
| `version` | BIGINT | 否 | 1 | 乐观锁版本号，至少为 1 |
| `created_by` | BIGINT | 是 | NULL | 创建人员工 ID，外键 |
| `created_at` | DATETIME(6) | 否 | 当前时间 | 创建时间 |
| `updated_by` | BIGINT | 是 | NULL | 最后修改人员工 ID，外键 |
| `updated_at` | DATETIME(6) | 否 | 当前时间 | 修改时自动更新 |

## 账号与登录

### `iam_account` 登录账号

保存登录凭据、账号状态和最近一次成功登录的信息，员工通过 `org_employee.account_id` 关联账号。

| 字段 | 类型 | 可空 | 默认值或生成方式 | 字段说明 |
| --- | --- | :---: | --- | --- |
| `id` | `BIGINT` | 否 | 自增 | 登录账号 ID（主键） |
| `login_name` | `VARCHAR(128)` | 否 | — | 登录名，去除首尾空格后不能为空，区分大小写，不可重复 |
| `password_hash` | `VARCHAR(255)` | 是 | `NULL` | 密码哈希，包含编码算法标识。未设置密码的账号无法登录 |
| `status` | `VARCHAR(16)` | 否 | `'PENDING'` | 账号状态，`PENDING` 待激活、`ACTIVE` 已启用、`FROZEN` 已冻结、`DISABLED` 已停用 |
| `is_freeze` | `BOOLEAN` | 是 | 虚拟生成列 | 是否冻结，当 `status = 'FROZEN'` 时为真 |
| `active` | `BOOLEAN` | 是 | 虚拟生成列 | 是否启用，当 `status = 'ACTIVE'` 时为真。登录还要求关联员工在职 |
| `login_type` | `VARCHAR(16)` | 是 | `NULL` | 最近一次成功登录的方式，`ACCOUNT` 为账号登录，`EMAIL` 为邮箱登录，`PHONE` 为手机号登录 |
| `login_method` | `VARCHAR(16)` | 否 | `ACCOUNT` | 开户配置，独立于最近成功登录方式 |
| `login_phone` | `VARCHAR(16)` | 是 | `NULL` | 规范化登录号码，全局唯一，普通联系电话不占用 |
| `activated_at` | `DATETIME(6)` | 是 | `NULL` | 首次设置密码的时间 |
| `activated` | `BOOLEAN` | 是 | 虚拟生成列 | 当 `activated_at IS NOT NULL` 时为真 |
| `last_login_at` | `DATETIME(6)` | 是 | `NULL` | 最近成功登录时间 |
| `frozen_at` | `DATETIME(6)` | 是 | `NULL` | 当前冻结开始时间 |
| `frozen_reason` | `VARCHAR(500)` | 是 | `NULL` | 本次冻结原因 |
| `client_id` | `VARCHAR(255)` | 是 | `NULL` | 最近一次成功登录时客户端提供的终端 ID，未传入时为空 |
| `created_at` | `DATETIME(6)` | 否 | `CURRENT_TIMESTAMP(6)` | 账号创建时间 |
| `updated_at` | `DATETIME(6)` | 否 | `CURRENT_TIMESTAMP(6)` | 账号记录最后更新时间。数据有变化时自动更新 |

### `iam_session` 登录会话

记录账号的登录会话及其最晚有效时间，续期时沿用原会话。

| 字段 | 类型 | 可空 | 默认值或生成方式 | 字段说明 |
| --- | --- | :---: | --- | --- |
| `id` | `BIGINT` | 否 | 自增 | 会话 ID（主键） |
| `account_id` | `BIGINT` | 否 | — | 登录此会话的账号 ID。外键引用 `iam_account.id` |
| `expires_at` | `DATETIME(6)` | 否 | — | 会话的绝对到期时间，当前为登录后 7 天，刷新令牌不会延长此期限 |

### `iam_session_token` 会话令牌

每次登录或刷新时保存一对令牌的哈希，并保留刷新令牌的使用状态以识别重复使用。

| 字段 | 类型 | 可空 | 默认值或生成方式 | 字段说明 |
| --- | --- | :---: | --- | --- |
| `refresh_hash` | `BINARY(32)` | 否 | — | Refresh Token 的 SHA-256 哈希，长度为 32 字节（主键） |
| `access_hash` | `BINARY(32)` | 否 | — | Access Token 的 SHA-256 哈希，长度为 32 字节，不可重复 |
| `session_id` | `BIGINT` | 否 | — | 所属会话 ID，删除会话时级联删除该会话的全部令牌记录。外键引用 `iam_session.id` |
| `access_expires_at` | `DATETIME(6)` | 否 | — | 访问令牌到期时间，当前为签发后 15 分钟，且受会话到期时间限制 |
| `refresh_used` | `BOOLEAN` | 否 | `FALSE` | 刷新令牌是否已使用。重复提交已用令牌会撤销所属会话 |

## 部门与任职

### `org_department` 部门

保存部门的基本信息、上下级关系和协作设置，通过上级部门 ID 组成部门树。

| 字段 | 类型 | 可空 | 默认值或生成方式 | 字段说明 |
| --- | --- | :---: | --- | --- |
| `id` | `BIGINT` | 否 | 自增 | 部门 ID（主键） |
| `parent_id` | `BIGINT` | 是 | `NULL` | 上级部门 ID，顶层部门为空。禁止指向自身或下级部门。外键引用 `org_department.id` |
| `code` | `VARCHAR(64)` | 否 | — | 部门编号，去除首尾空格后不能为空，不可重复 |
| `name` | `VARCHAR(128)` | 否 | — | 部门名称，同一上级下不可重名，顶层部门之间也不可重名 |
| `description` | `TEXT` | 是 | `NULL` | 部门说明 |
| `dept_type` | `VARCHAR(64)` | 是 | `NULL` | 组织类型编码 |
| `biz_type` | `VARCHAR(64)` | 是 | `NULL` | 部门的业务类型编码 |
| `owner_id` | `BIGINT` | 是 | `NULL` | 部门所有人的员工 ID，主管名单由 `org_department_manager` 单独维护。外键引用 `org_employee.id` |
| `is_outer` | `BOOLEAN` | 否 | `FALSE` | 是否为外部协作部门 |
| `outer_name` | `VARCHAR(128)` | 是 | `NULL` | 部门在外部协作中使用的名称 |
| `im_group_id` | `VARCHAR(255)` | 是 | `NULL` | 部门关联的群聊 ID |
| `im_group_enabled` | `BOOLEAN` | 否 | `FALSE` | 是否启用部门群聊 |
| `enabled` | `BOOLEAN` | 否 | `TRUE` | 部门是否启用，默认部门树仅显示启用的部门 |
| `sort_order` | `INT` | 否 | `0` | 部门排序值，按升序排列，值相同时按部门 ID 升序排列 |
| `created_by` | `BIGINT` | 是 | `NULL` | 创建部门的员工 ID。外键引用 `org_employee.id` |
| `updated_by` | `BIGINT` | 是 | `NULL` | 最后更新部门的员工 ID。外键引用 `org_employee.id` |
| `created_at` | `DATETIME(6)` | 否 | `CURRENT_TIMESTAMP(6)` | 部门创建时间 |
| `updated_at` | `DATETIME(6)` | 否 | `CURRENT_TIMESTAMP(6)` | 部门记录最后更新时间。数据有变化时自动更新 |

### `org_employee_department` 员工任职

记录员工的主部门和兼职部门，同一员工与同一部门只能建立一条任职关系。

| 字段 | 类型 | 可空 | 默认值或生成方式 | 字段说明 |
| --- | --- | :---: | --- | --- |
| `employee_id` | `BIGINT` | 否 | — | 任职员工 ID。联合主键成员，外键引用 `org_employee.id` |
| `department_id` | `BIGINT` | 否 | — | 任职部门 ID。联合主键成员，外键引用 `org_department.id` |
| `is_primary` | `BOOLEAN` | 否 | `FALSE` | `TRUE` 表示主部门，`FALSE` 表示兼职部门。唯一索引限制每人最多一个主部门，后端要求普通在职员工必须有主部门，超管可无部门 |
| `created_at` | `DATETIME(6)` | 否 | `CURRENT_TIMESTAMP(6)` | 此条任职关系的创建时间 |

### `org_department_manager` 部门主管

记录每个部门的一名或多名主管，主管身份本身不授予业务权限。

| 字段 | 类型 | 可空 | 默认值或生成方式 | 字段说明 |
| --- | --- | :---: | --- | --- |
| `department_id` | `BIGINT` | 否 | — | 所管理的部门 ID，删除部门时级联删除主管关联。联合主键成员，外键引用 `org_department.id` |
| `employee_id` | `BIGINT` | 否 | — | 主管的员工 ID。联合主键成员，外键引用 `org_employee.id` |

### `org_department_follow_up` 部门跟进人

记录负责跟进部门的员工，一个部门可指定多名跟进人。

| 字段 | 类型 | 可空 | 默认值或生成方式 | 字段说明 |
| --- | --- | :---: | --- | --- |
| `department_id` | `BIGINT` | 否 | — | 被跟进的部门 ID，删除部门时级联删除跟进关系。联合主键成员，外键引用 `org_department.id` |
| `follower_id` | `BIGINT` | 否 | — | 跟进人的员工 ID。联合主键成员，外键引用 `org_employee.id` |

## 员工与关联资料

### `org_employee_sequence` 工号计数

按前缀保存自动工号的取号进度，建档事务加锁后推进。

| 字段 | 类型 | 可空 | 默认值或生成方式 | 字段说明 |
| --- | --- | :---: | --- | --- |
| `prefix` | `VARCHAR(16)` | 否 | — | 工号前缀主键，初始化为 ZD |
| `next_value` | `BIGINT` | 否 | — | 下次尝试使用的序号 |

### `org_employee` 员工档案

保存员工的基本资料、直属上级、在职状态、联系方式及关联登录账号。

| 字段 | 类型 | 可空 | 默认值或生成方式 | 字段说明 |
| --- | --- | :---: | --- | --- |
| `id` | `BIGINT` | 否 | 自增 | 员工 ID，供任职、授权、飞书绑定等关联表引用（主键） |
| `account_id` | `BIGINT` | 是 | `NULL` | 登录账号 ID，未开通账号时为空，一个账号最多关联一名员工。外键引用 `iam_account.id` |
| `employee_no` | `VARCHAR(64)` | 否 | — | 员工编号，去除首尾空格后不能为空，不可重复 |
| `name` | `VARCHAR(128)` | 否 | — | 员工姓名，去除首尾空格后不能为空 |
| `pinyin` | `VARCHAR(512)` | 是 | `NULL` | 姓名拼音 |
| `sex` | `VARCHAR(32)` | 是 | `NULL` | 性别选项编码 |
| `birthday` | `DATE` | 是 | `NULL` | 出生日期 |
| `avatar` | `VARCHAR(2048)` | 是 | `NULL` | 头像文件地址 |
| `signature` | `VARCHAR(2048)` | 是 | `NULL` | 签名图片地址 |
| `description` | `LONGTEXT` | 是 | `NULL` | 个人介绍 |
| `manager_id` | `BIGINT` | 是 | `NULL` | 直属上级的员工 ID，无上级时为空。禁止将本人设为上级或形成循环汇报关系。外键引用 `org_employee.id` |
| `job_title` | `VARCHAR(128)` | 是 | `NULL` | 职位名称 |
| `level_code` | `VARCHAR(64)` | 是 | `NULL` | 员工的组织层级选项编码，部门树深度另见 `org_department_hierarchy.org_level` |
| `employment_status` | `VARCHAR(16)` | 否 | `'PENDING'` | 在职状态，`PENDING` 待入职、`ACTIVE` 在职、`LEFT` 已离职 |
| `resignation_date` | `DATETIME(6)` | 是 | `NULL` | 实际办理离职的时间 |
| `resignation_reason` | `VARCHAR(500)` | 是 | `NULL` | 本次离职原因 |
| `entry_date` | `DATE` | 是 | `NULL` | 入职日期 |
| `phone` | `VARCHAR(32)` | 是 | `NULL` | 联系电话 |
| `phone_status` | `BOOLEAN` | 否 | `FALSE` | 是否隐藏手机号。启用后员工查询返回空值，数据库保留原号码 |
| `email` | `VARCHAR(254)` | 是 | `NULL` | 员工邮箱，可用于邮箱登录。非空地址必须唯一，比较时忽略大小写 |
| `user_area` | `VARCHAR(128)` | 是 | `NULL` | 用户所在地区 |
| `user_language` | `VARCHAR(64)` | 是 | `NULL` | 用户的语言偏好 |
| `user_time_zone` | `VARCHAR(64)` | 是 | `NULL` | 用户的时区设置 |
| `biz_type` | `VARCHAR(64)` | 是 | `NULL` | 员工的业务类型编码 |
| `is_hecom_staff` | `BOOLEAN` | 否 | `FALSE` | 是否为红圈员工 |
| `is_outer` | `BOOLEAN` | 否 | `FALSE` | 是否为外部协作人员 |
| `outer_name` | `VARCHAR(128)` | 是 | `NULL` | 员工在外部协作中使用的名称 |
| `created_by` | `BIGINT` | 是 | `NULL` | 创建档案的员工 ID，系统初始化时可为空。外键引用 `org_employee.id` |
| `updated_by` | `BIGINT` | 是 | `NULL` | 最后更新档案的员工 ID。外键引用 `org_employee.id` |
| `created_at` | `DATETIME(6)` | 否 | `CURRENT_TIMESTAMP(6)` | 档案创建时间 |
| `updated_at` | `DATETIME(6)` | 否 | `CURRENT_TIMESTAMP(6)` | 档案最后更新时间。数据有变化时自动更新 |

### `org_employee_feishu_account` 员工飞书账号

记录员工与飞书通讯录成员的一对一绑定关系，同一租户下的同一成员只能绑定一名员工。

| 字段 | 类型 | 可空 | 默认值或生成方式 | 字段说明 |
| --- | --- | :---: | --- | --- |
| `employee_id` | `BIGINT` | 否 | — | 绑定飞书账号的员工 ID，每名员工最多一条绑定记录。主键，外键引用 `org_employee.id` |
| `tenant_key` | `VARCHAR(128)` | 否 | — | 飞书企业租户标识，与 `user_id` 组成联合唯一键 |
| `user_id` | `VARCHAR(128)` | 否 | — | 飞书通讯录成员在该租户内的用户 ID |
| `bound_at` | `DATETIME(6)` | 否 | `CURRENT_TIMESTAMP(6)` | 首次绑定或最近一次换绑的时间，重复提交相同绑定时保持不变 |

### `org_employee_follow_up` 员工跟进人

记录员工之间的跟进关系，区分被跟进的员工与负责跟进的员工。

| 字段 | 类型 | 可空 | 默认值或生成方式 | 字段说明 |
| --- | --- | :---: | --- | --- |
| `employee_id` | `BIGINT` | 否 | — | 被跟进的员工 ID，删除该员工时级联删除对应的跟进关系。联合主键成员，外键引用 `org_employee.id` |
| `follower_id` | `BIGINT` | 否 | — | 跟进人的员工 ID。联合主键成员，外键引用 `org_employee.id` |

### `org_employee_finance` 员工财务资料

按员工保存银行账户和备用金累计金额，每名员工最多一份财务资料。

| 字段 | 类型 | 可空 | 默认值或生成方式 | 字段说明 |
| --- | --- | :---: | --- | --- |
| `employee_id` | `BIGINT` | 否 | — | 财务资料所属的员工 ID。主键，外键引用 `org_employee.id` |
| `bank_account` | `VARCHAR(128)` | 是 | `NULL` | 银行账号，按文本保存以保留前导零 |
| `bank` | `VARCHAR(255)` | 是 | `NULL` | 开户银行名称 |
| `loan_amount` | `DECIMAL(19,2)` | 否 | `0.00` | 累计备用金借款金额，不能为负 |
| `refund_amount` | `DECIMAL(19,2)` | 否 | `0.00` | 累计备用金退还金额，不能为负 |
| `accumulative_deduction_amount` | `DECIMAL(19,2)` | 否 | `0.00` | 累计报销抵扣金额，不能为负 |
| `balance` | `DECIMAL(21,2)` | 是 | 存储生成列 | 备用金结余，计算公式为 `loan_amount - refund_amount - accumulative_deduction_amount` |

## 角色与权限

### `iam_role` 角色

保存角色定义及其管理归属，员工实际获得的数据范围由 `iam_employee_role` 中的授权记录决定。

| 字段 | 类型 | 可空 | 默认值或生成方式 | 字段说明 |
| --- | --- | :---: | --- | --- |
| `id` | `BIGINT` | 否 | 自增 | 角色 ID（主键） |
| `code` | `VARCHAR(64)` | 否 | — | 唯一的角色编码，创建后不可通过接口修改。`ORG_ADMIN` 为系统保留编码 |
| `name` | `VARCHAR(128)` | 否 | — | 角色的显示名称 |
| `description` | `TEXT` | 是 | `NULL` | 角色职责或用途说明 |
| `is_builtin` | `BOOLEAN` | 否 | `FALSE` | 是否为内置角色。内置角色由系统维护，普通角色编辑接口不能修改 |
| `is_sys` | `TINYINT` | 否 | `(is_builtin)` | 是否为系统预置角色，取值为 0 或 1。插入时默认沿用 `is_builtin` 的值 |
| `role_type` | `INT` | 是 | `NULL` | 角色类型，1 为标准角色，2 为业务角色。历史记录允许为空 |
| `business_name` | `VARCHAR(128)` | 是 | `NULL` | 业务对象 API 编码，对应 `sys_object.code`。中文名实时查目录，标准角色为空 |
| `biz_type` | `VARCHAR(64)` | 是 | `NULL` | 角色的业务类型编码 |
| `department_id` | `BIGINT` | 是 | `NULL` | 角色所属部门 ID，可为空。该字段不限定员工的授权范围。外键引用 `org_department.id` |
| `owner_id` | `BIGINT` | 是 | `NULL` | 角色所有人的员工 ID。外键引用 `org_employee.id` |
| `is_outer` | `BOOLEAN` | 否 | `FALSE` | 是否为外部协作角色 |
| `outer_name` | `VARCHAR(128)` | 是 | `NULL` | 角色在外部协作中使用的名称 |
| `enabled` | `BOOLEAN` | 否 | `TRUE` | 角色是否启用，停用后其授权不再生效 |
| `created_by` | `BIGINT` | 是 | `NULL` | 创建角色的员工 ID，系统预置角色可为空。外键引用 `org_employee.id` |
| `updated_by` | `BIGINT` | 是 | `NULL` | 最后更新角色的员工 ID。外键引用 `org_employee.id` |
| `created_at` | `DATETIME(6)` | 否 | `CURRENT_TIMESTAMP(6)` | 角色创建时间 |
| `updated_at` | `DATETIME(6)` | 否 | `CURRENT_TIMESTAMP(6)` | 角色记录最后更新时间。数据有变化时自动更新 |
| `version` | `BIGINT` | 否 | `1` | PATCH、完整 PUT、部门合并迁移角色归属均递增。PATCH 必须校验原版本 |

[V5 角色管理迁移](../src/main/resources/db/migration/V5__role_management.sql) 只为无业务关联且具备内置及预置标识的 `ORG_ADMIN` 补齐标准类型。其他空类型仅在没有业务值且无项目成员引用时按标准角色展示，未知类型保留待核对。业务角色目前只支持 `project3X__bm`，对应 `crm_project_member.business_roles_bm_id` 引用的角色。

删除角色前先检查 `iam_employee_role.role_id`、`crm_project_member.business_roles_bm_id` 和 `iam_group_member.role_id`，任何引用均阻止删除。通过后在同一事务中先删除 `iam_role_permission` 再删除角色，跟进人关系由已有外键级联清理。

### `iam_role_code_sequence` 角色建议编码计数器

| 字段 | 类型 | 可空 | 默认值或生成方式 | 字段说明 |
| --- | --- | :---: | --- | --- |
| `id` | `TINYINT` | 否 | — | 主键，固定为 1 |
| `last_number` | `BIGINT` | 否 | — | 上次取号的非负整数，空库从 0 初始化 |

V5 使用已有 `roleApi` 编码中不带前导零的 1～18 位正整数后缀最大值初始化。取号事务锁定单行后递增并跳过已占编码，可跳号。手工输入或取号后冲突由 `uq_iam_role_code` 兜底。

### `iam_role_follow_up` 角色跟进人

记录负责跟进角色的员工，跟进关系本身不授予该角色的权限。

| 字段 | 类型 | 可空 | 默认值或生成方式 | 字段说明 |
| --- | --- | :---: | --- | --- |
| `role_id` | `BIGINT` | 否 | — | 被跟进的角色 ID，删除角色时级联删除对应的跟进关系。联合主键成员，外键引用 `iam_role.id` |
| `follower_id` | `BIGINT` | 否 | — | 跟进人的员工 ID。联合主键成员，外键引用 `org_employee.id` |

### `iam_permission` 权限点

登记后端可校验和分配的业务权限，并标明每个权限点能否限定到部门范围。

| 字段 | 类型 | 可空 | 默认值或生成方式 | 字段说明 |
| --- | --- | :---: | --- | --- |
| `code` | `VARCHAR(100)` | 否 | — | 权限编码，供后端鉴权使用，如 `org.employee.read`（主键） |
| `name` | `VARCHAR(128)` | 否 | — | 权限的中文名称，如“查看员工” |
| `supports_department_scope` | `BOOLEAN` | 否 | `FALSE` | 是否支持部门范围。当前仅查看部门、查看员工支持部门范围，其他权限要求全公司授权 |

### `iam_role_permission` 角色权限

记录角色与权限点的多对多关系，内置超管按身份动态获得全部权限，无需逐项写入本表。

| 字段 | 类型 | 可空 | 默认值或生成方式 | 字段说明 |
| --- | --- | :---: | --- | --- |
| `role_id` | `BIGINT` | 否 | — | 获得权限的角色 ID。联合主键成员，外键引用 `iam_role.id` |
| `permission_code` | `VARCHAR(100)` | 否 | — | 授予该角色的权限编码。联合主键成员，外键引用 `iam_permission.code` |

### `iam_employee_role` 员工角色授权

为员工授予指定角色和数据范围，同一员工在同一范围内不能重复获得同一角色。

| 字段 | 类型 | 可空 | 默认值或生成方式 | 字段说明 |
| --- | --- | :---: | --- | --- |
| `id` | `BIGINT` | 否 | 自增 | 授权记录 ID，撤销角色时用于定位具体授权（主键） |
| `employee_id` | `BIGINT` | 否 | — | 获得角色的员工 ID。外键引用 `org_employee.id` |
| `role_id` | `BIGINT` | 否 | — | 被授予的角色 ID。外键引用 `iam_role.id` |
| `scope_type` | `VARCHAR(20)` | 否 | — | 数据范围，`COMPANY` 为全公司，`DEPARTMENT` 为指定部门，`DEPARTMENT_TREE` 为指定部门及其启用的下级部门 |
| `department_id` | `BIGINT` | 是 | `NULL` | 授权范围的起始部门 ID，全公司授权必须为空，两种部门授权必须指定。外键引用 `org_department.id` |
| `granted_at` | `DATETIME(6)` | 否 | `CURRENT_TIMESTAMP(6)` | 授予角色的时间 |
| `granted_by` | `BIGINT` | 是 | `NULL` | 执行授权的员工 ID，首次自动创建超管时为空。外键引用 `org_employee.id` |

## 部门层级视图

### `org_department_hierarchy` 部门层级

从顶层部门开始递归计算所有部门的节点级别，包含停用部门，调整上级后查询即可得到新的层级。

| 字段 | 类型 | 字段说明 |
| --- | --- | --- |
| `id` | `BIGINT` | 当前部门 ID，取自 `org_department.id` |
| `parent_id` | `BIGINT` | 上级部门 ID，取自 `org_department.parent_id`，顶层部门为空 |
| `org_level` | `BIGINT` | 节点级别，顶层为 1，每向下一级加 1 |
