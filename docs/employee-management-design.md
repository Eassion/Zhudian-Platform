# 筑电科技员工管理接口设计 V1.0

**实现版**　依据《筑电科技员工管理后端接口设计方案 V1.0》（`1(1).md`）整理，基线为后端提交 `1464e3c`。接口已在本地后端实现。网关配置见 [README](../README.md#员工激活邀请投递)。

本期围绕员工入职、账号激活、日常调整和离职，设计 **17 个接口，其中扩展 5 个、新增 12 个**。另复用 8 个接口。数据转移、权限组及域管理、审批流汇总不在本期范围。

## 一、范围与现状

| 阶段 | 扩展 | 新增 | 验收目标 |
| --- | ---: | ---: | --- |
| P0 | 4 | 6 | 前端可识别当前用户，按权限查员工，一次保存资料及关联关系，批量执行六种操作 |
| P1 | 1 | 6 | 支持手机号密码登录、邀请激活和统计，独立维护银行资料，解释员工有效权限来源 |

### 接口导航

下表沿用原方案编号。点击功能可跳转到请求、响应和处理规则。

| 编号 | 阶段 | 变更 | 请求 | 设计小节 |
| --- | --- | --- | --- | --- |
| 01 | P0 | 扩展 | `GET /api/org/employees` | [员工综合分页查询](#01-员工综合分页查询) |
| 02 | P0 | 扩展 | `GET /api/org/employees/{id}` | [员工详情](#02-员工详情) |
| 03 | P0 | 扩展 | `POST /api/org/employees` | [新建员工及关联信息](#03-新建员工及关联信息) |
| 04 | P0 | 扩展 | `PUT /api/org/employees/{id}` | [编辑员工及关联信息](#04-编辑员工及关联信息) |
| 05 | P0 | 新增 | `GET /api/auth/me` | [当前登录用户及有效权限](#05-当前登录用户及有效权限) |
| 06 | P0 | 新增 | `PUT /api/org/employees/batch/roles` | [批量分配角色](#06-批量分配角色) |
| 07 | P0 | 新增 | `PUT /api/org/employees/batch/manager` | [批量分配直属上级](#07-批量分配直属上级) |
| 08 | P0 | 新增 | `PUT /api/org/employees/batch/account-status` | [批量启用或冻结账号](#08-批量启用或冻结账号) |
| 09 | P0 | 新增 | `POST /api/org/employees/batch/resign` | [批量办理离职](#09-批量办理离职) |
| 10 | P0 | 新增 | `PUT /api/org/employees/batch/departments` | [批量调整部门](#10-批量调整部门) |
| 11 | P1 | 扩展 | `POST /api/auth/login` | [手机号加密码登录](#11-手机号加密码登录) |
| 12 | P1 | 新增 | `POST /api/org/employees/{id}/activation-invitations` | [发送或重发激活邀请](#12-发送或重发激活邀请) |
| 13 | P1 | 新增 | `POST /api/auth/activate` | [完成员工账号激活](#13-完成员工账号激活) |
| 14 | P1 | 新增 | `GET /api/org/employees/activation-summary` | [员工激活统计](#14-员工激活统计) |
| 15 | P1 | 新增 | `GET /api/org/employees/{id}/finance` | [查询员工财务资料](#15-查询员工财务资料) |
| 16 | P1 | 新增 | `PUT /api/org/employees/{id}/bank-account` | [保存银行资料](#16-保存银行资料) |
| 17 | P1 | 新增 | `GET /api/org/employees/{id}/effective-permissions` | [查询员工有效权限](#17-查询员工有效权限) |

### 相对基线的变更

| 基线能力 | 本次变更 |
| --- | --- |
| [员工档案与任职](employee-api.md)要求手填工号，编辑资料与调岗分开 | 支持自动编号。保留现有档案字段及响应外层，新增可选账号、任职、角色配置 |
| 员工可见范围和指定部门筛选可分别命中两条任职 | 将两个条件约束在同一条任职记录上，列表、总数和统计使用相同的范围规则 |
| [账号维护](employee-account-api.md)只允许超管，开通时需要密码 | P0 复用现有开通方式。P1 支持待激活账号，增加独立的账号权限点 |
| [认证会话](auth-api.md)支持账号和邮箱，`login_type` 记录最近成功登录方式 | 新增 `PHONE`，单独保存配置的登录方式、首次激活和最近登录时间 |
| [角色授权](role-api.md)可查分配记录，按请求校验有效权限 | 当前用户和指定员工共用权限计算，区分已分配角色和当前有效访问能力 |
| [数据库](database-design.md)已有员工财务表和余额生成列 | 新增独立读写接口，普通员工列表和详情不加载财务数据 |

### 调用约定与权限

请求体使用 JSON。路径和请求中的 ID 均为正整数，员工路径中的 `{id}` 表示员工 ID。日期使用 `YYYY-MM-DD`，时间沿用项目 UTC 约定。以下响应中的省略、null 和空数组各有不同含义。

- `/api/org/**` 和 `GET /api/auth/me` 使用 Bearer 访问令牌。`POST /api/auth/login` 与`POST /api/auth/activate` 允许未登录访问，均先通过 `GET /api/auth/csrf` 取得 CSRF 请求头及 Cookie。
- 员工资料按 `org.employee.read` 对应的范围裁剪。档案、汇报关系、调岗、离职要求全公司 `org.employee.manage`。部门树使用 `org.department.read`。读取员工授权要求 `org.role.read`，授权变更要求 `org.role.assign` 及对相关权限点的委派资格。
- 新增 `org.account.read`、`org.account.manage`、`org.employee.finance.read`、`org.employee.finance.manage`。分别控制账号摘要、账号操作、财务读取和银行维护。均要求全公司授权，初始只向超管开放。写权限不自动授予读取敏感字段的权限。
- 目标持有超管授权时沿用超管保护。服务端以当前操作者的实际权限逐项校验，不能靠前端隐藏按钮代替。无权读取的账号或角色字段建议省略，同时禁止借相应筛选、排序或统计推断其值。有权读取但未开户时 `accountStatus=null`，已授权查看但没有角色时 `roles=[]`。
- 请求参数错误用 400，身份无效用 401，权限不足用 403，资源不存在或越出可见范围用 404，唯一性或业务状态冲突用 409。建议发送邀请触发频率限制时返回 429。错误响应沿用 Problem Details，批量操作另附逐项原因。

## 二、P0 员工基础管理

### 01 员工综合分页查询

`GET /api/org/employees` · 扩展 · 200

| 参数 | 类型及默认值 | 规则 |
| --- | --- | --- |
| `keyword` | string，可选 | 现有姓名、工号搜索扩展至可搜索的手机号、邮箱，保留 128 字符上限 |
| `departmentId`、`includeChildren` | long、boolean，默认 false | 指定部门时可展开下级，主属和兼职均可命中 |
| `roleId` | long | 按已分配的角色筛选，需要角色读取权限 |
| `roleIds` | long 集合 | 逗号分隔，命中任一已分配角色，需要角色读取权限。可与部门查询组合 |
| `employeeType` | string | `INTERNAL` 内部、`EXTERNAL` 外部，映射 `is_outer` |
| `status` | string | 任职状态 `PENDING / ACTIVE / LEFT` |
| `accountStatus` | string | 账号状态 `PENDING / ACTIVE / FROZEN / DISABLED` |
| `activated` | boolean | P1 启用，按是否完成首次激活筛选 |
| `name`、`jobTitle`、`phone` | string | 姓名、职位、联系电话独立筛选，与其他条件取交集 |
| `sortBy`、`sortOrder` | string | 支持 `id / employeeNo / name / jobTitle / entryDate / primaryDepartment / phone / roles / activated`，方向 `ASC / DESC`，默认 `id ASC`。部门只按可见的主部门排序，电话只按脱敏结果排序，角色按首个显示的角色名称排序。角色及激活排序分别需要角色及账号读取权限 |
| `page`、`size` | integer | 从 0 开始，默认 0 和 20，每页 1～100 条 |

```json
{
  "items": [{
    "id": 101, "employeeNo": "ZD000101", "name": "张三", "jobTitle": "项目经理",
    "phone": "138****0000", "phoneHidden": false, "email": "employee@example.com",
    "employeeType": "INTERNAL", "employmentStatus": "ACTIVE",
    "accountStatus": "ACTIVE", "activated": true, "activatedAt": "2026-12-01T09:00:00",
    "managerId": 12, "managerName": "李经理", "entryDate": "2026-12-01",
    "primaryDepartment": {"id": 10, "name": "工程部"},
    "additionalDepartments": [{"id": 11, "name": "设计部"}],
    "roles": [{"id": 3, "name": "项目经理"}]
  }],
  "total": 1, "page": 0, "size": 20
}
```

**查询步骤**

1. 计算员工读取范围 V。选中部门时得到部门集合 D，按 `includeChildren` 决定是否包含后代。仅当员工存在一条任职，其部门在 V 与 D 的交集中，才允许命中。交集为空返回空页。全公司范围且未选部门时保留无部门员工。
2. 在员工查询上使用 `EXISTS` 检查任职和角色。姓名等条件与权限条件一起作用于分页及总数。`phoneHidden=true` 时普通查询返回 `phone=null`，`phone` 筛选和 `keyword` 中的号码匹配都排除此号码。示例的未隐藏号码采用列表掩码，掩码不可回写。
3. 按白名单映射排序列，同值以员工 ID 稳定排序。先分页得到员工 ID，再批量查询本页的任职、上级、账号、角色。角色按 ID 去重，仅返回可见部门和允许披露的摘要，避免逐人加载。
4. 例如张三主属工程部、兼职设计部，调用者只可查看设计部。按工程部筛选时不得返回张三，按设计部筛选时不得附带工程部名称。局部范围下 `primaryDepartment=null` 也可能表示主部门不可见。

### 02 员工详情

`GET /api/org/employees/{id}` · 扩展 · 200

先按员工范围定位目标，保留现有 `employee` 和 `departments`，再分别加载允许读取的摘要。部门按主属优先排列，`roles` 保留各条授权范围，不能用列表中的角色去重结果代替。账号未开通且有权查看时 `account=null`。下例展示具备全部读取权限时的结果。

```json
{
  "employee": {
    "id": 101, "employeeNo": "ZD000101", "name": "张三", "jobTitle": "项目经理",
    "managerId": 12, "managerName": "李经理", "employmentStatus": "ACTIVE",
    "entryDate": "2026-12-01", "phone": null, "phoneHidden": true,
    "email": "employee@example.com", "employeeType": "INTERNAL"
  },
  "departments": [{"departmentId": 10, "departmentName": "工程部", "primary": true}],
  "account": {
    "loginName": "employee101", "loginMethod": "EMAIL", "status": "ACTIVE",
    "activated": true, "activatedAt": "2026-12-01T09:00:00", "lastLoginAt": "2026-12-17T08:10:00"
  },
  "roles": [{"id": 301, "roleId": 3, "roleName": "项目经理", "scopeType": "DEPARTMENT_TREE", "departmentId": 10}]
}
```

`roles[].id` 是授权记录 ID。上级姓名也需校验可见性。财务资料单独走 15，飞书绑定沿用现有独立接口。

### 03 新建员工及关联信息

`POST /api/org/employees` · 扩展 · 201，返回可见的员工详情及 Location

以下为 P1 完整请求。P0 可省略 `account` 只建档，或沿用 `loginName / password / status` 开通账号。仅在 P1 开放 `PHONE` 和 `sendInvitation`。

管理端也可在新建时提交 `generateInitialPassword: true` 与 `account.loginMethod: PHONE / EMAIL`，由服务端生成每个账号的随机初始密码。操作者须有员工维护和账号维护权限。生成密码的请求不传 `account.password`，且不能同时发送邀请。生成的密码只随创建回执的 `initialPassword` 字段返回，响应禁止缓存。账号保持待激活，首次登录须改密后才能访问业务接口。

```json
{
  "employeeNo": null, "name": "张三", "phone": "13800000000", "phoneHidden": false,
  "email": "employee@example.com", "employeeType": "INTERNAL", "jobTitle": "项目经理",
  "managerId": 12, "employmentStatus": "ACTIVE", "entryDate": "2026-12-17",
  "primaryDepartmentId": 10, "additionalDepartmentIds": [11, 12],
  "account": {"loginMethod": "PHONE", "sendInvitation": true},
  "roleGrants": [{"roleId": 3, "scopeType": "DEPARTMENT_TREE", "departmentId": 10}]
}
```

| 字段组 | 校验与默认值 |
| --- | --- |
| `name / employeeNo` | 姓名必填，最多 128 字符。工号最多 64 字符，手填优先，全局唯一，离职后保留 |
| `phone / phoneHidden / email` | 电话最多 32 字符，隐藏默认 false。邮箱去首尾空白、转小写，空白转 null，非空校验格式、全局唯一且最多 254 字符。所选登录方式的标识必填且唯一 |
| `employeeType / jobTitle / entryDate` | 默认内部员工，职位可空且最多 128 字符，入职日期可空 |
| `employmentStatus / managerId` | 未传状态沿用 `PENDING`。上级可空，指定时检查存在性、在职状态和汇报链 |
| `primaryDepartmentId / additionalDepartmentIds` | 普通在职员工必须有一个主部门，兼职去重且不得重复主部门，新增任职指向启用部门 |
| `account` | 需账号管理权限。P1 邀请模式可不传密码，建立待激活账号。新建时未传 `loginName` 的生成建议见第七节 |
| `roleGrants` | 需角色分配权限，沿用在职、启用角色、授权范围和委派校验。无权操作任意一项时拒绝整次请求 |

**工号生成**　工号省略、null 或空白时，由独立计数记录加锁取号，使用前缀 `ZD` 加至少六位顺序号，例如 `ZD000001`。计数从 1 开始，跳过手工已占用的工号。依靠唯一索引处理并发冲突，自动编号有限次重试，手工冲突返回 409。禁止用员工记录数推算下一号。

**事务顺序**　校验操作者和所有关联写权限 → 校验唯一性和最终任职 → 插入员工 → 保存主兼职 → 按需创建并关联账号 → 写入授权 → 记录待发送邀请 → 提交。任一步数据库写入失败则回滚全部变更。提交成功后再发送邀请，渠道失败只重试消息，不能重复建档。

写入后的详情仍按操作者读取范围裁剪。无权查看目标时只确认员工 ID，其余档案字段不回显。账号及角色摘要按各自的读权限返回。

### 04 编辑员工及关联信息

`PUT /api/org/employees/{id}` · 扩展 · 200，返回更新后的可见详情

沿用完整档案更新，保留工号和姓名必填约束。新建时的自动取号不应用于编辑。旧请求可继续只提交资料。职位、邮箱、上级、入职日期等既有可空字段仍按完整资料处理。新增关联字段需要区分缺省和显式值，建议按下表绑定请求。

| 输入 | 缺省 | 显式提交 |
| --- | --- | --- |
| `phoneHidden / employeeType` | 保留原值 | 更新对应标志。原号码隐藏且没有新号码时保留原号码，禁止把掩码当号码 |
| 主部门及兼职 | 两项都不传时保留 | 同时提交两项才全量替换，单传一项建议返回 400。超管可用 `null` 和 `[]` 清空任职 |
| `account` | 保留原账号 | 单独校验账号管理权限，复用账号状态和会话撤销规则。禁止用 null 删除账号 |
| `roleGrants` | 保留原授权 | 完整数组替换，`[]` 清空可撤销授权。受保护授权不可越权撤销，冲突时整次失败 |

例如只调整职位，保留任职、角色和账号时，提交完整资料并省略三个关联分组。

```json
{
  "employeeNo": "ZD000101", "name": "张三", "managerId": 12, "jobTitle": "高级项目经理",
  "employmentStatus": "ACTIVE", "entryDate": "2026-12-17", "phone": null,
  "phoneHidden": true, "email": "employee@example.com"
}
```

编辑前读取完整原始任职和授权，禁止用局部可见摘要推断删除项。校验最终汇报链、主部门及超管存续条件。调岗清理不再符合条件的主管，离职复用 09 的清理规则。变更登录手机号或邮箱时校验唯一性及变更人身份，原目的地的未使用邀请失效。变更已开户员工的邮箱、登录手机号或待激活账号的联系方式需要账号维护权限和对目标权限的委派资格，并撤销旧会话。

## 三、P0 当前身份与授权

### 05 当前登录用户及有效权限

`GET /api/auth/me` · 新增 · 200

只根据访问令牌识别当前员工，无需员工 ID 或其他业务权限。无有效会话返回 401。登录或恢复会话后调用，切换身份、授权或部门结构变化时重新获取。前端据此更新菜单、路由和按钮，并在权限收窄后退出失去访问权的页面。

```json
{
  "accountId": 201, "employeeId": 101, "employeeNo": "ZD000101", "username": "employee101",
  "name": "张三", "avatar": null, "primaryDepartment": {"id": 10, "name": "工程部"},
  "isSuperAdmin": false,
  "roles": [{"id": 3, "code": "PROJECT_MANAGER", "name": "项目经理"}],
  "permissionCodes": ["org.employee.read"],
  "permissionScopes": [{"permissionCode": "org.employee.read", "scopeType": "DEPARTMENT_TREE", "departmentId": 10}]
}
```

`accountId` 与 `employeeId` 分别标识登录账号和档案。无部门超管的 `primaryDepartment` 可为 null。`isSuperAdmin` 由有效的内置超管授权和账号、任职状态共同决定。禁止按固定用户名或 ID 判断。与 17 共用权限计算，前端结果只用于展示，服务端每次请求仍检查对应权限。

## 四、P0 批量操作

### 统一提交与错误处理

五个接口覆盖六项操作，启用和冻结共用 08。建议每批按去重后的 `employeeIds` 处理 1～100 名员工，全部 ID 须为正整数。每批一次提交，已达到目标状态的员工记入 `unchanged`。成功返回 200，`total = affected + unchanged`。

```json
{"total": 3, "affected": 2, "unchanged": 1}
```

建议批量业务冲突返回 409。对越权目标不得披露其他员工的姓名、账号或任职信息。

```json
{
  "status": 409, "code": "EMPLOYEE_BATCH_CONFLICT",
  "detail": "存在不满足操作条件的员工，本次未执行任何修改",
  "errors": [{"employeeId": 102, "reason": "该员工尚未开通登录账号"}]
}
```

1. 在同一个 `OrganizationWrites.runIdentityChange` 事务内取得现有内置角色锁，重查操作者身份，按 ID 顺序加载目标和关联记录。
2. 对每名员工检查可管理范围与委派资格，基于变更后的整批数据检查汇报链、主部门唯一性及最后一名有效超管。不能只按变更前的状态逐人判断。
3. 校验全部通过才写入差异、撤销会话并清理失效主管。发生冲突或数据库异常则全批回滚。单人与批量入口复用事务内业务方法，避免循环调用会自行提交的单人接口。

### 06 批量分配角色

`PUT /api/org/employees/batch/roles` · 新增 · `org.role.assign`

```json
{"employeeIds":[101,102,103],"mode":"ADD","roleGrants":[{"roleId":3,"scopeType":"COMPANY","departmentId":null}]}
```

| `mode` | 动作 |
| --- | --- |
| `ADD` | 默认追加，已持有相同授权时跳过 |
| `REMOVE` | 仅移除指定角色和指定范围的组合，保留同角色其他范围 |
| `REPLACE` | 用完整目标集算出新增和撤销项。建议只有此模式允许空数组 |

授权键由员工、角色、范围类型和范围部门组成。`COMPANY` 不传部门或传 null，`DEPARTMENT` 和 `DEPARTMENT_TREE` 分别表示指定部门、指定部门及下级。新增时要求目标员工在职、角色和范围部门启用。每一项新增和撤销都检查委派权限。内置角色只能由超管按全公司范围管理。撤销在职超管前须安排有效主部门。

### 07 批量分配直属上级

`PUT /api/org/employees/batch/manager` · 新增 · `org.employee.manage`

```json
{"employeeIds":[101,102,103],"managerId":12}
```

`managerId` 必须显式给出，null 表示清除。指定上级须在职，不能属于本批目标员工。将整批变更覆盖到原汇报关系后，从每个受影响节点向上检查自身引用和循环，全部通过再统一更新 `manager_id`。本操作不设置部门主管。

### 08 批量启用或冻结账号

`PUT /api/org/employees/batch/account-status` · 新增 · 账号管理权限

```json
{"employeeIds":[101,102,103],"status":"FROZEN","reason":"临时暂停系统使用"}
```

`status` 仅接受 `ACTIVE` 和 `FROZEN`，`reason` 为操作原因，建议最多 500 字符。未开户员工不能直接启用。冻结记录时间和原因，立即撤销所有会话，保留在职状态、激活历史、任职、授权和业务记录。启用请求须检查激活资格，已激活账号恢复 `ACTIVE`，未激活账号恢复 `PENDING`。禁止冻结最后一名有效超管。

### 09 批量办理离职

`POST /api/org/employees/batch/resign` · 新增 · `org.employee.manage`

```json
{"employeeIds":[101,102],"reason":"员工离职"}
```

本期直接办理离职。对发生状态变化的员工写入 `LEFT`、离职时间和原因，撤销全部会话，清理失效的部门主管关系。保留档案、历史任职、账号、激活历史和角色分配。离职人员不得继续登录或激活。重复提交已离职人员不覆盖原离职时间和原因。复职需重新校验任职及原有授权。

### 10 批量调整部门

`PUT /api/org/employees/batch/departments` · 新增 · `org.employee.manage`

```json
{"employeeIds":[101,102,103],"primaryDepartmentId":10,"additionalDepartmentIds":[11,12],"mode":"REPLACE"}
```

| `mode` | 使用字段 | 最终任职规则 |
| --- | --- | --- |
| `CHANGE_PRIMARY` | `primaryDepartmentId` | 更换主部门，保留其他有效兼职。新主部门原为兼职时自动提升，旧主部门默认不转兼职 |
| `ADD_ADDITIONAL` | `additionalDepartmentIds` | 增加兼职，已有兼职去重，不得把主部门重复列为兼职 |
| `REMOVE_ADDITIONAL` | `additionalDepartmentIds` | 只移除指定兼职，不能删除主部门 |
| `REPLACE` | 两项均显式提交 | 全量替换。普通在职员工不能缺少主部门，无部门超管允许空集合 |

新增任职必须指向启用部门。每名员工先移除不保留的关系或降级旧主部门，再设置新主部门，避免同一员工短暂出现两个主部门。移出某部门时清理对应主管关系，仍在该部门兼职则保留。上述模式均不改变角色授权范围。

## 五、P1 手机号登录和激活

### 11 手机号加密码登录

`POST /api/auth/login` · 扩展 · 200，沿用双令牌响应

```json
{"loginType":"PHONE","username":"13800000000","password":"<用户输入的密码>","clientId":"web-01"}
```

前端账号框识别登录名与手机号，传 `ACCOUNT` 或 `PHONE`，邮箱选项传 `EMAIL`。账号查登录名，邮箱查员工邮箱，手机号查规范化后的唯一登录号码。沿用 [CSRF、密码校验、访问令牌与刷新 Cookie](auth-api.md)。本期不含短信免密登录。

在职员工的已激活启用账号可正常登录。有初始密码的待激活账号仅获[首次改密权限](auth-api.md#新员工首次登录)。成功时写入 `login_type`、`client_id` 和 `last_login_at`。失败、刷新会话均不覆盖这些值。返回的 `username` 始终是账号登录名。

```json
{"sessionId":"42","username":"employee101","accessToken":"<访问令牌>"}
```

`loginMethod` 用于开户配置，`loginType` 表示本次登录选项。登录名和邮箱方式继续可用，手机号登录需显式配置 `PHONE`。

### 12 发送或重发激活邀请

`POST /api/org/employees/{id}/activation-invitations` · 新增 · 账号管理权限

请求只传渠道，服务端从员工档案取收件地址，避免调用方任意指定目的地。`EMAIL` 使用邮箱，`SMS` 使用手机号，建议先交付邮件渠道。

```json
{"channel":"EMAIL"}
```

建议已成功交给发送服务时返回 200。`expiresIn` 单位为秒，下面的 1800 是示例值。不得向管理端返回验证码、完整收件地址或激活凭证。

```json
{"channel":"EMAIL","destination":"e***@example.com","expiresIn":1800,"sent":true}
```

- 仅允许为在职、已开户、无初始密码、尚未激活且状态为 `PENDING` 的员工发送。冻结、停用、已激活或缺少有效目的地时拒绝。
- 以账号和渠道限制发送频率。重发时锁定账号，在同一事务内令原邀请失效并签发新邀请。发送前重新检查该邀请仍为最新有效版本。
- 提交后再投递。建议已入队未发送时返回 202 和 `sent=false`。发送异常保留可重试任务，重试前作废原凭证并重新签发，任务及日志均不保存明文凭证。未接入的渠道明确提示不可用，不能返回发送成功。

### 13 完成员工账号激活

`POST /api/auth/activate` · 新增 · 204，无响应体

```json
{"activationToken":"<一次性激活凭证>","password":"<员工设置的密码>"}
```

1. 使用一次性凭证摘要定位邀请，校验有效期、使用状态、作废状态和当前接收身份。失效、重复或过期使用统一提示凭证不可用。
2. 沿用现有密码策略，至少 12 个字符，UTF-8 编码不超过 72 字节。进入事务后锁定账号和邀请，复查在职、待激活、未冻结、未停用及邀请版本。启用企业额度时还需原子校验占用数量。
3. 写入密码哈希、真实首次激活时间和 `ACTIVE` 状态，条件更新邀请为已使用并作废其他邀请。并发提交同一凭证最多成功一次。失败时账号和凭证状态一起回滚。
4. 成功后由员工调用 11 登录，不在激活响应中签发登录令牌。单人账号维护和批量启用均不得绕过上述条件。

### 账号状态与任职状态

激活表示首次设密已完成，账号状态决定当前是否启用，任职状态决定员工是否在职。三者分别判断。

| 场景 | 任职状态 | 账号状态 | 已激活 | 允许登录 |
| --- | --- | --- | --- | --- |
| 仅有档案 | ACTIVE | 无账号 | 否 | 否 |
| 等待激活 | ACTIVE | PENDING | 否 | 否 |
| 首次激活成功 | ACTIVE | ACTIVE | 是 | 是 |
| 激活前冻结 | ACTIVE | FROZEN | 否 | 否 |
| 激活前解除冻结 | ACTIVE | PENDING | 否 | 否 |
| 激活后冻结 | ACTIVE | FROZEN | 是 | 否 |
| 激活后解除冻结 | ACTIVE | ACTIVE | 是 | 是 |
| 停用 | ACTIVE | DISABLED | 保留 | 否 |
| 离职 | LEFT | 保留 | 保留 | 否 |

初始化超管、员工首次改密或历史邀请激活时写入 `activated_at`。数据库根据该时间是否为空生成 `activated`。后续修改密码、冻结、解冻和离职均保留首次激活时间。

### 14 员工激活统计

`GET /api/org/employees/activation-summary` · 新增 · 200

建议要求员工查看和账号读取权限。按调用者可见的员工 ID 去重统计，联接账号时保留未开户员工。企业级额度信息仅向有权查看的管理员返回。默认不限制激活人数。

```json
{
  "totalEmployees":42,"activeEmployees":41,"activatedCount":39,
  "unactivatedCount":3,"frozenCount":1,"activationLimit":null,"availableCount":null
}
```

| 字段 | 统计口径 |
| --- | --- |
| `totalEmployees / activeEmployees` | 可见员工总数及其中任职状态为 `ACTIVE` 的人数 |
| `activatedCount / unactivatedCount` | 以全部可见员工为基数，按激活标记划分。未开户计入未激活，两者之和等于总人数 |
| `frozenCount` | 账号为 `FROZEN` 的人数，可与已激活或未激活重叠 |
| `activationLimit / availableCount` | 企业上限和剩余额度。无限制时均为 null。启用前需明确离职、冻结是否释放额度，不能用调用人局部统计推算企业余量 |

## 六、P1 财务与权限汇总

### 15 查询员工财务资料

`GET /api/org/employees/{id}/finance` · 新增 · 200

要求 `org.employee.finance.read`，建议同时检查员工可见范围。独立查询 `org_employee_finance`，默认只显示银行账号末四位。账户过短时全部遮盖。建议未建财务记录时返回 404，避免把无记录显示为已有零余额。

```json
{
  "employeeId":101,"bank":"示例银行","bankAccount":"************1234",
  "loanAmount":"5000.00","refundAmount":"1000.00",
  "accumulativeDeductionAmount":"1500.00","balance":"2500.00"
}
```

金额按数据库 DECIMAL 精确计算，接口以保留两位小数的字符串传输。`balance` 使用已有生成列，等于累计借款 `loanAmount` 减累计退还 `refundAmount` 再减累计抵扣 `accumulativeDeductionAmount`。前端负责显示格式与中文大写。

### 16 保存银行资料

`PUT /api/org/employees/{id}/bank-account` · 新增 · 建议成功返回 204

要求 `org.employee.finance.manage`，建议同时检查员工可见范围。写入与查看独立授权。只允许 `bank` 和 `bankAccount` 两个字段。

```json
{"bank":"示例银行","bankAccount":"0012345678901234"}
```

开户行最多 255 字符，账号最多 128 字符，使用字符串保留前导零。已有记录只修改开户行时省略 `bankAccount`，保留原账号。首次保存建议两个字段都必填。拒绝掩码回写和金额字段。按 `employee_id` 新增或更新，仅修改银行列，不能用整行替换覆盖借款、退还和抵扣历史。响应和日志不输出明文银行账号。

### 17 查询员工有效权限

`GET /api/org/employees/{id}/effective-permissions` · 新增 · 200

要求 `org.role.read` 并建议检查目标员工可见性。复用 05 的权限计算，额外返回角色来源。建议增加 `accessEnabled`、`inactiveReason` 用于解释不可访问状态。

```json
{
  "employeeId":101,"name":"张三","isSuperAdmin":false,
  "accessEnabled":true,"inactiveReason":null,
  "roles":[{"id":3,"name":"项目经理","enabled":true}],
  "permissions":[{
    "code":"org.employee.read","name":"查看员工",
    "scopes":[{"scopeType":"DEPARTMENT_TREE","departmentId":10,"departmentName":"工程部"}],
    "sourceRoles":[{"id":3,"name":"项目经理"}]
  }]
}
```

1. 先判断目标是否可使用系统。非在职、无账号、待激活、冻结或停用时返回 `accessEnabled=false`、原因及空的有效权限集合。历史分配可查已有员工角色接口。
2. 有效超管返回全部登记权限点，范围均为 `COMPANY`，来源为 `ORG_ADMIN`。普通员工只计算启用角色、有效部门和该范围可生效的权限点。
3. 按权限编码合并。全公司覆盖同一权限的局部范围，多个部门范围取并集，部门树按启用的父子关系展开判定。局部授权不能使仅支持全公司的权限点生效。
4. 返回去重的 `scopes` 和 `sourceRoles`。05 将同一结果投影为 `permissionCodes` 和 `permissionScopes`。角色停用、部门调整或撤销分配后，下一次查询应反映最新结果。

## 七、数据存储与复用接口

### 数据存储

开发环境使用 [organization-schema.sql](../organization-schema.sql) 初始化空库。各表字段、类型和约束统一见[数据库表设计](database-design.md)。

- `org_employee` 保存档案、联系方式、在职状态及离职时间和原因。`org_employee_sequence` 负责工号取号。
- `iam_account` 保存登录身份和账号状态。`login_method` 表示开户配置，`login_type` 记录最近一次成功登录方式。
- `iam_activation_invitation` 保存邀请与投递任务。激活凭证和接收地址只存摘要。
- `org_employee_finance` 独立保存银行资料和金额，余额由数据库生成。

**手机号**　联系电话可以重复。只为启用手机号登录的账号写入规范化的 `login_phone`，该字段全局唯一。联系方式变更、登录号码更新和旧邀请作废在同一事务内完成。

**登录名**　`iam_account.login_name` 非空且唯一。开户时优先使用显式指定的登录名，省略时使用员工编号。发生冲突返回 409。后续修改工号不自动更改登录名。

### 复用接口

以下八条沿用现有路径，新增入口应复用同一套业务校验。组合保存和批量操作在服务层共用事务，避免前端逐次调用产生部分提交。

| 现有请求 | 用途 |
| --- | --- |
| `GET /api/org/departments/tree` | 选择主部门、兼职部门及授权范围 |
| `GET /api/org/roles` | 角色选择与筛选 |
| `GET /api/org/employees/{id}/roles` | 查看已分配角色和授权记录 ID |
| `POST /api/org/employees/{id}/roles` | 单人授予角色 |
| `DELETE /api/org/employees/{id}/roles/{grantId}` | 按授权记录撤销 |
| `PUT /api/org/employees/{id}/departments` | 单人调岗 |
| `GET /api/org/employees/{id}/account` | 查询登录账号 |
| `PUT /api/org/employees/{id}/account` | 开通、启用、冻结或维护登录账号 |

具体入参见[部门管理](department-api.md)、[角色与授权](role-api.md)、[员工任职](employee-api.md)和[账号管理](employee-account-api.md)。P1 落地时单人入口也要执行激活和冻结检查。管理员设置初始密码后，员工须首次登录改密激活。已通过邀请开户但尚未激活的员工必须自行激活。

## 八、实施顺序与验收

| 顺序 | 接口 | 关键验收场景 |
| --- | --- | --- |
| 1 | 05 | 无部门超管能加载完整菜单。普通员工撤权后重新请求，权限和菜单同步收窄 |
| 2 | 01、02 | 跨部门兼职员工不重复，越权筛选不能命中，不可用隐藏手机号搜索，详情无财务信息 |
| 3 | 03、04 | 并发建档工号不重复。最后一条授权写入失败时档案、任职、账号一起回滚。旧格式编辑保留关联数据 |
| 4 | 06～10 | 同批两名超管全部被冻结时整批拒绝。汇报链成环或一人不符合调岗条件时无人被修改。重复请求不会重复计数 |
| 5 | 11～14 | 原账号和邮箱登录可用。重发后旧邀请无效，同一凭证并发激活仅一次成功。激活前解冻仍待激活，隐藏额度时不泄露企业人数 |
| 6 | 15、16 | 账号前导零保留，查询脱敏，掩码回写被拒绝。单改开户行后原借款、抵扣和余额不变 |
| 7 | 17 | 多角色授权合并，停用角色不生效，冻结或离职员工无有效访问能力。本人有效权限与 05 一致 |

### 本版采用的业务规则

| 议题 | 实现方式 |
| --- | --- |
| 工号及批量提交 | `ZD000001` 格式，每批最多 100 人，按最终状态整批提交或回滚 |
| 新账号激活 | 首次登录改密时记录激活时间，冻结和解冻保留该时间 |
| 登录标识 | 新账号未指定登录名时使用工号。普通联系电话可重复，登录手机号规范化后唯一。大陆 11 位手机号自动补 `+86`，其他地区要求显式国际区号。管理员变更号码时未引入额外短信验证 |
| 邀请投递 | 开户时可通过 `account.channel` 指定，默认 PHONE 走 SMS，其余走 EMAIL。同一账号同一渠道 60 秒内限一次，有效期 30 分钟，含首次最多投递三次。网关未配置时返回 503 |
| 激活额度 | 企业默认无限制。启用上限前明确冻结和离职是否释放额度 |
| 权限 | 继续使用现有角色、权限点和数据范围。新增账号和财务权限初始仅对超管开放，后续按职责授权 |
| 响应细节 | 邀请已排队返回 202，无财务记录返回 404，保存银行信息返回 204。无账号读取权限时不可用原因统一为 `ACCOUNT_UNAVAILABLE`，非在职时为 `NOT_EMPLOYED` |
