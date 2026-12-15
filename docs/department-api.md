# 部门管理接口

对应[部门管理需求](department-management.md)。本文只约定后端接口和前端调用顺序。所有路径均相对 `/api/org/departments`，请求带 `Authorization: Bearer <accessToken>`，带请求体时使用 `application/json`。表中「根路径」表示直接使用此前缀，无尾斜杠。

**已有调用需要调整两处。** 停用部门须先预览，再调用专用停用接口。删除部门也须先预览，并在删除请求头中传确认凭据。两种操作跳过确认均会失败。

## 1. 权限

| 操作 | 所需权限 |
| --- | --- |
| 查询树、列表、详情、已有主管 | `org.department.read`，按当前授权范围返回 |
| 新建、修改、排序、主管候选及设置、预览和执行 | 全公司 `org.department.manage` |
| 合并、停用涉及任职 | 还需全公司 `org.employee.manage`，涉及超管任职时仅超管可执行 |
| 合并迁移所属角色 | 还需全公司 `org.role.manage`，且有权管理相应角色的权限点 |
| 合并或停用涉及部门范围授权 | 还需全公司 `org.role.assign`，且可分配所涉及的权限点 |

超管可操作全部部门。授权范围在实际提交时重新检查。主管身份本身不增加权限。

## 2. 浏览、筛选和编辑

| 方法与路径 | 用途和成功响应 |
| --- | --- |
| GET `/tree` | 返回节点数组，每项包含 `department` 和递归的 `children`。默认只含启用部门，`includeDisabled=true` 包含停用部门 |
| GET 根路径 | 返回可见部门数组，支持下表中的组合条件 |
| GET `/{id}` | 返回部门详情 |
| POST 根路径 | 新建部门，返回 201、部门对象和 Location |
| PUT `/{id}` | 更新资料或重新启用，返回 200 和部门对象 |

| 列表条件 | 规则 |
| --- | --- |
| `departmentId` | 限定所选部门，省略时查询全部可见部门 |
| `includeChildren` | 默认 true，包含所选部门及所有下级。false 只查所选部门 |
| `enabled` | true 查启用，false 查停用，省略查两种状态 |
| `keyword` | 匹配名称或编号中的连续文本，最多 128 个字符 |

例如 `GET /api/org/departments?departmentId=10&includeChildren=true&enabled=true&keyword=业务`。列表按 `sortOrder`、`id` 升序返回，树按此顺序组织同级节点。树的展开、收起、左键菜单和取消编辑由前端控制。

新建或编辑请求示例

```json
{
  "parentId": 10,
  "name": "业务一部",
  "deptType": "DEPARTMENT",
  "description": "负责华东客户",
  "enabled": true
}
```

- `name` 必填，最多 128 个字符，同级唯一。`parentId` 传 null 或省略代表顶层，`description` 可空，最多 8000 个字符。编辑时提交完整名称、上级和描述，防止误清空。
- `deptType` 支持 `COMPANY` 和 `DEPARTMENT`，新建默认后者。`code` 省略或留空时新建自动生成、编辑保留原值，也可传入最多 64 个字符的唯一编号。复制始终自动编号。
- `enabled` 新建默认 true，编辑省略时保留。重新启用传 true，须先启用上级。新建或改挂时上级必须启用，禁止循环。省略 `sortOrder` 时新增或改挂追加到末尾，原地编辑保留顺序。
- 「保存并新建」每次调用一次 POST，成功后清空表单并保留所选上级。

部门对象包含 `id`、以上资料字段及 `createdBy`、`updatedBy`、`createdAt`、`updatedAt`。人员用员工 ID 表示，时间按项目默认 UTC 连接返回 ISO 本地日期时间。详情额外返回以下字段。

| 字段 | 含义 |
| --- | --- |
| `parentName`、`parentLevel` | 上级名称和级别。顶层或上级不可见时为空 |
| `orgLevel` | 当前级别，顶层为 1 |
| `createdByName`、`updatedByName` | 创建人和最后更新人姓名，没有记录时为空 |
| `managers` | 主管数组，每项含员工 `id` 和 `name` |

## 3. 同级排序

1. 进入调整模式时读取 `GET /tree?includeDisabled=true`，保存每组完整的初始顺序。拖拽只允许同一上级内移动。取消时丢弃本地调整。
2. 保存时向 `PUT /order` 一次提交所有有变化的组。顶层组使用 `parentId: null`。每组须包含该上级下全部部门，包括停用节点。不能跨级、缺项、重复 ID 或重复提交同一组。
3. 传入可选的 `originalIds` 可检测并发调整，建议始终传入。成功返回 204，按组从 1 开始重排。任一组校验失败时整批回滚。保存后刷新各处部门树缓存。

```json
{
  "groups": [
    {"parentId": 10, "originalIds": [11, 12, 13], "ids": [13, 11, 12]},
    {"parentId": 11, "originalIds": [21, 22], "ids": [22, 21]}
  ]
}
```

## 4. 部门主管

| 方法与路径 | 约定 |
| --- | --- |
| GET `/{id}/managers` | 返回已有主管数组，格式与详情一致 |
| GET `/{id}/manager-candidates?keyword=张` | 按姓名或员工编号搜索在职成员，省略关键字返回全部候选。每项含 `id`、`name`、`employeeNo` 和 `primary`，true 表示主属，false 表示兼职 |
| PUT `/{id}/managers` | 提交 `{"employeeIds":[101,102]}` 全量替换，提交 `{"employeeIds":[]}` 清空。返回更新后的主管数组 |

停用部门不能设置主管。重复 ID、非在职员工和非本部门员工会导致整次更新失败。员工离职或不再任职于该部门时自动解除主管关系。

## 5. 影响预览和二次确认

第一步，向 `POST /{id}/preview` 提交操作和目标。更换来源、目标或操作后必须重新预览。预览不修改数据库。

| operation | targetId | 用户确认后执行 | 成功响应 |
| --- | --- | --- | --- |
| MERGE | 必填，启用的目标部门 | POST `/{id}/merge` | 200，目标部门 ID |
| DISABLE | 有在职主属员工时必填，停用范围外的启用部门 | POST `/{id}/disable` | 200，已停用的源部门 ID |
| COPY | 新副本的上级，null 表示顶层 | POST `/{id}/copy` | 201，新根部门 ID 和 Location |
| DELETE | 省略 | DELETE `/{id}` | 204，无响应体 |

例如合并部门 11 到 12，先向 `POST /api/org/departments/11/preview` 发送以下请求。

```json
{"operation":"MERGE","targetId":12}
```

预览结果示例

```json
{
  "operation": "MERGE",
  "sourceName": "业务一部",
  "targetName": "业务二部",
  "departmentCount": 3,
  "depth": 2,
  "employeeCount": 6,
  "membershipCount": 6,
  "receiverCount": 0,
  "duplicateMemberships": 1,
  "managerCount": 2,
  "followerCount": 1,
  "ownedRoleCount": 1,
  "grantCount": 3,
  "duplicateGrants": 1,
  "treeGrantCount": 1,
  "copyName": null,
  "conflicts": [],
  "confirmation": "<服务端返回的确认凭据>"
}
```

| 预览字段 | 统计口径 |
| --- | --- |
| `departmentCount`、`depth` | 含源节点的子树节点数及相对深度，叶子均为 1。下级总数为节点数减 1 |
| `employeeCount`、`membershipCount` | 直接处理的去重员工人数和任职记录数。合并只迁移源部门直属任职，停用覆盖整棵子树，复制为 0 |
| `receiverCount`、`duplicateMemberships` | 停用需接收的在职主属人数，以及迁往目标时会重复的任职数 |
| `managerCount`、`followerCount` | 已登记的去重主管人数和跟进关系数。停用保留跟进关系 |
| `ownedRoleCount` | 归属所处理部门的角色数量。停用保留角色归属，合并改挂到目标 |
| `grantCount`、`duplicateGrants`、`treeGrantCount` | 直接关联的授权数、合并时重复的授权数、其中部门树范围的授权数 |
| `copyName` | 复制后根部门名称，与源名称不同时展示重名处理结果 |
| `conflicts`、`confirmation` | 冲突原因数组及确认凭据。有冲突时凭据为空，应阻止确认并提示原因 |

第二步，弹窗展示影响范围和操作后果，用户确认后发送执行请求。取消时直接丢弃凭据。上述示例调用 `POST /api/org/departments/11/merge`。

```json
{"targetId":12,"confirmation":"<原样传回本次预览的 confirmation>"}
```

删除通过请求头 `X-Department-Confirmation` 传回凭据。凭据有效期 5 分钟，绑定操作者、操作、部门、目标和相关记录。服务端在写入事务中重新校验。单实例默认使用启动时随机密钥，重启后旧预览失效。多实例需统一设置环境变量 `CRM_DEPARTMENT_CONFIRMATION_KEY`，使用至少 32 字节的随机密钥。

### 各操作的结果

- 合并禁止选择自身或下级，遇到目标下同名子部门时返回冲突。直属下级按原顺序追加到目标下。主兼职去重后保留主属身份。迁移有效主管、跟进人、归属角色及范围授权，再删除源部门。同一员工、角色、范围类型和目标的重复授权合并为一条。**须提示用户部门树授权覆盖范围可能随挂接关系改变。**
- 停用先不传目标即可查看需接收人数，再选接收部门重新预览。清除范围内所有任职、主管和指向这些部门的授权。仅在职主属员工转接，只有兼职受影响的员工保留原主部门。全公司授权保留。重新启用只恢复当前节点状态。
- 复制按操作前的结构创建启用节点，保留组织类型、说明和内部顺序。重名时依次追加「（复制）」「（复制2）」等。只复制结构，不复制员工、主管、跟进、角色或授权。既有上级的部门树授权按新结构生效。
- 删除仅允许无子部门、无任职、无所属角色、无部门范围授权的节点。停用的子部门也会阻止删除。随源节点清理其主管和跟进关系。

当前数据库中直接关联部门的表见[数据库设计](database-design.md)。尚未建模的业务模块后续增加部门引用时，须同步扩展影响预览和迁移逻辑。

## 6. 异常和刷新

业务错误可读取响应的 `detail`。400 表示参数错误，401 需要续期或重新登录，403 表示无操作权限，404 表示记录不存在或不可见，409 表示业务冲突、预览失效或数据变更。出现 409 时刷新并重新预览，避免自动重复提交。成功后刷新树、列表、详情和相关人员数据。
