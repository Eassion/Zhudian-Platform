# 部门管理接口设计

[接口设计索引](api-design.md) · [部门管理需求](department-management.md) · [员工任职](employee-api.md) · [角色与授权](role-api.md)

部门上下级存储在 `org_department.parent_id`，节点层级由视图实时计算。同级排序只改排序值，调整上级会影响整棵子树的层级和授权覆盖范围。下文示例中的短路径以 `/api/org/departments` 为前缀。

**已有调用需要调整两处。** 停用部门须先预览，再调用专用停用接口。删除部门也须先预览，并在删除请求头中传确认凭据。两种操作跳过确认均会失败。

## 1. 权限

| 操作 | 所需权限 |
| --- | --- |
| 查询树、列表、详情、已有主管 | `org.department.read`，按当前授权范围返回 |
| 新建、修改、排序、主管候选及设置、预览和执行 | 全公司 `org.department.manage` |
| 合并、停用涉及任职 | 还需全公司 `org.employee.manage`，涉及超管任职时仅超管可执行 |
| 合并迁移所属角色 | 还需全公司 `org.role.manage`，且有权管理相应角色的权限点 |
| 合并或停用涉及部门范围授权 | 还需全公司 `org.role.assign`，且可分配所涉及的权限点 |

合并或停用涉及标准权限组引用时，须由超管处理。预览的 `groupMemberCount` 和 `groupScopeCount` 分别统计源部门范围内的成员引用行数与指定范围行数，详见[标准权限组设计](standard-permission-group-design.md)。

超管可操作全部部门。授权范围在实际提交时重新检查。主管身份本身不增加权限。

## 2. 浏览、筛选和编辑

### 查询可见部门树

`GET /api/org/departments/tree` · 200

`includeDisabled` 默认为 false，传 true 可包含停用部门。先按 `org.department.read` 的可见范围及状态过滤，按 `sortOrder`、`id` 升序为每个部门创建节点，再根据父 ID 把节点放到上级的 `children` 中。若上级不可见或被过滤，该节点作为可见子树的根返回。没有可见部门时返回空数组。

返回示例中 `department` 是基本信息，`children` 中每个节点重复同一结构。

```json
[
  {
    "department": {
      "id": 11, "parentId": 10, "code": "SALES01", "name": "业务一部",
      "description": "负责华东客户", "enabled": true, "sortOrder": 1,
      "deptType": "DEPARTMENT", "createdBy": 1, "updatedBy": 1,
      "createdAt": "2026-12-01T09:00:00", "updatedAt": "2026-12-01T09:00:00"
    },
    "children": []
  }
]
```

### 筛选部门列表

`GET /api/org/departments` · 200，返回基本信息数组

| 列表条件 | 规则 |
| --- | --- |
| `departmentId` | 限定所选部门，省略时查询全部可见部门 |
| `includeChildren` | 默认 true，包含所选部门及所有下级。false 只查所选部门 |
| `enabled` | true 查启用，false 查停用，省略查两种状态 |
| `keyword` | 匹配名称或编号中的连续文本，最多 128 个字符 |

例如 `GET /api/org/departments?departmentId=10&includeChildren=true&enabled=true&keyword=业务`。列表按 `sortOrder`、`id` 升序返回，树按此顺序组织同级节点。树的展开、收起、左键菜单和取消编辑由前端控制。

先验证所选部门的可见性和存在性，失败返回 404。选中节点并要求包含下级时，广度优先收集整棵子树的 ID，与可见范围取交集，再按状态和关键字过滤。匹配区分大小写。返回扁平数组，无分页。

### 查询部门详情

`GET /api/org/departments/{id}` · 200

先校验可见范围，再读取部门。无权查看该记录或部门不存在返回 404。`org_department_hierarchy` 计算其在完整组织中的级别，可见子树的根级别可能大于 1。详情将基本字段直接展开在顶层，不含树节点的 `department` 包装。

基本字段与树节点内的部门对象一致。`createdBy`、`updatedBy` 是员工 ID，`createdAt`、`updatedAt` 按项目默认 UTC 连接返回不带时区后缀的日期时间。详情额外返回以下字段。

| 字段 | 含义 |
| --- | --- |
| `parentName`、`parentLevel` | 上级名称和级别。顶层或上级不可见时为空 |
| `orgLevel` | 当前级别，顶层为 1 |
| `createdByName`、`updatedByName` | 创建人和最后更新人姓名，没有记录时为空 |
| `managers` | 主管数组，每项含员工 `id` 和 `name` |

### 新建部门

`POST /api/org/departments` · 201，返回部门基本信息，Location 指向新部门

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

编码自动生成时使用字母 D 和 32 位大写十六进制 UUID。自定义编号重复、同级或顶层同名返回 409。若指定上级，即使要创建停用节点也要求上级启用。数据库写入创建人、更新人和时间，事务内回读新节点。

### 编辑部门或重新启用

`PUT /api/org/departments/{id}` · 200，返回更新后的基本信息

使用与新建相同的字段。直接将启用节点改成停用会返回 409，须改用[级联停用部门](#级联停用部门)。请求变更上级时，沿新上级向上追溯，遇到自身或重复节点返回 409。改挂时更新当前节点的上级和排序，后代保留各自父 ID。下次计算部门树和数据范围时采用新关系。

重新启用传 `enabled=true`，上级须已启用。仅当前节点恢复启用，原下级状态、任职、主管和范围授权不会自动恢复。节点或上级不存在返回 404。

## 3. 同级排序

### 保存多组同级顺序

`PUT /api/org/departments/order` · 204，无响应体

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

服务端先建立完整父子索引。`groups` 和每组 `ids` 均不能为空。同一上级只能出现一次。若提供的 `originalIds` 与库中顺序不同，返回 409。再校验目标序列的长度和成员与库中同级部门完全一致，重复、漏项、跨级或重复分组返回 400。未提交 `originalIds` 时无法检测只有顺序变化的并发修改。

写入只更新 `sort_order` 和修改人，数据库维护修改时间。子树内部顺序、任职、主管和授权不变。

## 4. 部门主管

### 查询现任主管

`GET /api/org/departments/{id}/managers` · 200

复用部门详情可见性检查。关联 `org_department_manager`、员工和任职表，只返回仍在职且仍在该部门任职的主管，按员工 ID 排序。示例为 `[{"id":101,"name":"张三"}]`。没有主管时返回 `[]`。

### 搜索主管候选人

`GET /api/org/departments/{id}/manager-candidates` · 200

先检查全公司部门维护权限和部门启用状态。`keyword` 可选，最多 128 个字符。去首尾空白后在姓名或工号中匹配。只查当前部门的在职主属及兼职员工，主属排在前面，同组按员工 ID 升序。停用部门返回 409。

```json
[{"id":101,"name":"张三","employeeNo":"E101","primary":true}]
```

### 替换或清空主管

`PUT /api/org/departments/{id}/managers` · 200，返回现任主管数组

提交 `{"employeeIds":[101,102]}` 全量替换，提交 `{"employeeIds":[]}` 清空。提交时重新加载候选集，员工 ID 必须是正整数。重复 ID、已离职、调离或非本部门员工返回 400，部门已停用返回 409。通过后同一事务先删除原关系，再写入新关系并更新部门审计字段。任一插入失败时恢复原名单。

[员工状态变更](employee-api.md#编辑员工及变更在职状态)和[调岗](employee-api.md#全量替换主兼职部门)在各自的事务内清理失效主管关系，保留仍在该部门兼职的在职主管。

## 5. 影响预览和二次确认

### 预览操作影响

`POST /api/org/departments/{id}/preview` · 200，返回影响统计和冲突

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

**预览校验**　`DepartmentActions.plan` 在预览和执行时使用同一套规则。预览在只读事务中构造状态，执行在写锁内重新构造。服务端用 HMAC-SHA256 签名，校验的内容包括到期时间、操作者、操作类型、源与目标、子树以及本次操作需要的关联快照。

| 操作 | 除源和目标基本信息外的主要校验依据 |
| --- | --- |
| 合并 | 子树、目标下的同级节点、源和目标的任职、主管、跟进人、所属角色及范围授权 |
| 停用 | 整棵子树和接收部门的关联记录，包括主兼职标记和在职标记 |
| 复制 | 源子树、目标下的同级节点及计算后的新名称，无需迁移人员或授权 |
| 删除 | 源子树和源部门的关联记录 |

因此，即使主管人数不变，只要名单已更换，原合并确认也会失效。业务冲突会以 200 和非空 `conflicts` 返回，不签发凭据。操作类型错误、删除时传入目标等返回 400。源或目标不存在返回 404。执行用的三个 POST 均要求 `confirmation` 为 1 至 128 个字符的字符串，`targetId` 若提供须为正整数。

### 合并部门

`POST /api/org/departments/{id}/merge` · 200，响应体为目标 ID 数字

提交上方执行示例。目标必须启用且不能为自身或任意下级。目标下存在与待迁移直属子部门同名的节点，或排序值溢出时阻止合并。**确认前应提示原部门将删除，部门树授权覆盖范围可能改变。**

| 写入顺序 | 处理逻辑 |
| --- | --- |
| 1. 下级部门 | 原直属子部门按原顺序追加到目标末尾，更新其上级、排序和修改人。更深层节点保留原父 ID |
| 2. 员工任职 | 源为主属时先移除目标重复兼职。其他重复关系保留目标记录，再把剩余源任职改挂到目标 |
| 3. 主管和跟进人 | 合并仍在职且在目标任职的源主管，迁移跟进人。两类关系按各自的联合主键去重 |
| 4. 角色和授权 | 将 `iam_role.department_id` 改为目标。对同员工、角色、范围类型已有目标授权的源记录去重，再更新其余授权的部门 |
| 5. 删除源节点 | 更新目标审计字段，保留目标名称和编号。删除源部门，级联清理源主管及源跟进关系 |

以上步骤在同一事务完成。即使最后删除失败，已迁移的节点、任职、主管、跟进人和授权也回滚。统计中的授权数只包含直接以源为范围起点的记录，祖先部门树授权的实际覆盖范围按合并后的层级重新计算。

### 级联停用部门

`POST /api/org/departments/{id}/disable` · 200，响应体为源 ID 数字

先以 `{"operation":"DISABLE"}` 预览。若 `receiverCount` 大于 0，必须选择子树外已启用的接收部门并重新预览。执行示例为 `{"targetId":13,"confirmation":"<本次凭据>"}`。已停用的源节点不能重复停用。

1. 按源节点及所有下级 ID 删除主管关系和直接指向这些节点的部门范围授权，保留全公司授权。
2. 对范围内在职主属员工，先删除其在接收部门已有的重复兼职，再把主部门改为接收部门。
3. 移除停用范围内剩余的全部任职，包括兼职和非在职员工的任职。仅兼职受影响时范围外主部门不变。
4. 批量设置 `enabled=false` 并更新修改人。保留部门层级、基本信息、跟进人和角色归属。所有步骤作为一个事务提交或回滚。

### 复制部门结构

`POST /api/org/departments/{id}/copy` · 201，响应体为副本根 ID 数字，Location 指向副本

执行示例为 `{"targetId":10,"confirmation":"<本次凭据>"}`。目标为启用的上级部门或 null。预览中的 `copyName` 给出最终名称。

- 在写入前固定源子树，按广度优先顺序遍历。先插入副本根，再用旧 ID 到新 ID 的映射确定每个子节点的上级。即使目标位于源子树中，本次新增节点也不会被再次遍历。
- 根追加到目标末尾。重名依次追加「（复制）」「（复制2）」等，必要时截短原名称以留出后缀。子节点保留相对顺序和名称。目标末尾排序值达到整数上限时要求先排序。
- 新节点全部启用，保留组织类型和说明，重新生成编号并记录当前操作者。只复制结构，不复制员工、主管、跟进、角色或授权。上级既有部门树授权按新结构生效。任何节点插入失败都会回滚整个副本。

### 删除叶子部门

`DELETE /api/org/departments/{id}` · 204，无响应体

用 `{"operation":"DELETE"}` 预览，执行时无请求体，通过 `X-Department-Confirmation` 请求头发送凭据。任意下级（含停用）、任职、所属角色或部门范围授权都会阻止删除。删除时由外键级联清理当前节点的主管及跟进关系。凭据缺失或失效返回 409，源节点已不存在返回 404。

当前数据库中直接关联部门的表见[数据库设计](database-design.md)。尚未建模的业务模块后续增加部门引用时，须同步扩展影响预览和迁移逻辑。

## 6. 异常和刷新

业务错误可读取响应的 `detail`。400 表示参数错误，401 需要续期或重新登录，403 表示无操作权限，404 表示记录不存在或不可见，409 表示业务冲突、预览失效或数据变更。出现 409 时刷新并重新预览，避免自动重复提交。成功后刷新树、列表、详情和相关人员数据。

## 7. 验收场景

| 场景 | 预期结果 |
| --- | --- |
| 排序批次中第一组有效，第二组含跨级节点 | 返回 400，两组顺序均保持原状 |
| 预览合并后更换主管，人数不变 | 旧凭据返回 409，重新预览后才能确认 |
| 在合并的最后删除、停用的最后更新或复制中间节点时模拟数据库失败 | 原组织和相关记录完整，无副本残留 |
| 两个实例使用共享密钥并同时确认同一次复制 | 首个事务成功，另一次因目标下节点已变化而返回 409 |

实现入口见 [DepartmentController](../src/main/java/com/crm/organization/controller/DepartmentController.java)、[DepartmentService](../src/main/java/com/crm/organization/service/DepartmentService.java)、[DepartmentActions](../src/main/java/com/crm/organization/service/DepartmentActions.java)、[DepartmentConfirmation](../src/main/java/com/crm/organization/service/DepartmentConfirmation.java) 和 [DepartmentRelations](../src/main/java/com/crm/organization/repository/DepartmentRelations.java)。
