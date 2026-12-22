# 登录与会话接口设计

[接口设计索引](api-design.md) · [账号维护](employee-account-api.md) · [会话表设计](database-design.md)

一次成功登录创建一个会话。续期沿用会话 ID，每次都签发新的一对令牌。服务端通过数据库判断会话是否有效，因此冻结账号、员工离职或撤销会话后，尚未到期的访问令牌也会失效。

## 浏览器调用顺序

```mermaid
sequenceDiagram
    participant C as 浏览器
    participant A as 认证接口
    participant O as 组织接口
    C->>A: GET /api/auth/csrf
    A-->>C: headerName、token 和 CSRF Cookie
    C->>A: POST /api/auth/login，携带 CSRF 头和 Cookie
    A-->>C: sessionId、username、accessToken 和刷新 Cookie
    C->>O: 携带 Bearer 访问令牌
    alt 访问令牌已过期
        O-->>C: 401
        C->>A: POST /api/auth/refresh，携带 CSRF 头和 Cookie
        alt 会话仍可续期
            A-->>C: 200，轮换令牌对
            C->>O: 使用新令牌重试一次
        else 会话无效
            A-->>C: 401，清除刷新 Cookie
        end
    else 缺少业务权限
        O-->>C: 403
    end
```

客户端应让同一会话的并发请求共用一次续期结果。两个标签页也可能使用同一刷新 Cookie。若两个请求都带上旧值，后处理的请求会撤销整个会话。

## 接口明细

### 新员工首次登录

创建员工账号时，管理员可指定初始密码，也可由服务端为手机或邮箱登录账号生成随机初始密码。账号为 `PENDING` 且未激活。员工在职且密码正确时可取得受限会话，登录及刷新均返回 `activationRequired=true`。该会话无法读取 `/api/auth/me` 或访问组织接口。已经激活的历史账号和系统初始化管理员按原流程登录。

工作台自动弹窗。提交 `POST /api/auth/first-login`，携带当前 Bearer、CSRF 请求头及对应 Cookie，请求体为 `{"password":"<新密码>"}`。新密码不能与初始密码相同，至少 12 个字符，最多 72 个 UTF-8 字节。账号由受限会话确定。成功返回 204，写入激活时间、更新密码并撤销全部旧会话。用户使用新密码重新登录。飞书 OpenID 绑定暂不调用接口。

历史邀请开户没有初始密码，仍可使用[原邀请接口](employee-management-design.md#13-完成员工账号激活)。已有初始密码的待激活账号不能通过邀请绕过改密。

### 获取防伪令牌

`GET /api/auth/csrf` · 公开访问 · 200

无需请求体。Spring Security 使用 Cookie 保存 CSRF 信息，控制器返回应提交的请求头名和令牌。响应设置 `Cache-Control: no-store`。同一浏览器保留 Cookie，并按响应中 `headerName` 指定的名字发送 `token`。

```json
{"headerName":"X-XSRF-TOKEN","token":"<本次响应中的令牌>"}
```

登录、激活、首次改密、刷新、退出的 POST 均执行 CSRF 校验，缺失或校验失败通常返回 403，控制器不会处理请求。`/api/org/**` 使用 Bearer 认证，免于这项 CSRF 校验。

### 账号、手机号或邮箱登录

`POST /api/auth/login` · 需 CSRF · 200

| JSON 字段 | 类型 | 约束和处理 |
| --- | --- | --- |
| `loginType` | string | 可选，`ACCOUNT`、`EMAIL` 或 `PHONE`，省略时按账号查询 |
| `username` | string | 必填，非空白，最多 254 个字符，查询前去掉首尾空白 |
| `password` | string | 必填，非空白，最多 72 个字符，认证时另查 UTF-8 字节长度 |
| `clientId` | string | 可选，最多 255 个字符，仅记录本次登录终端 |

```json
{"loginType":"EMAIL","username":"zhangsan@example.com","password":"<用户输入的密码>","clientId":"web-01"}
```

账号模式将 `loginType` 改为 `ACCOUNT`，`username` 传登录名。服务端只按所选方式匹配。登录名使用 `iam_account.login_name` 的区分大小写比较，邮箱使用 `org_employee.email` 的不区分大小写比较。账号中即使含有 `@` 也遵循所选方式。

1. 在 `READ_COMMITTED` 事务中锁定匹配账号。员工必须在职。已激活且启用的账号获得普通会话，已配置初始密码的待激活账号仅获得改密权限。冻结和停用账号不能登录。
2. 校验密码。没有匹配账号时使用预先生成的占位哈希参与校验。请求字段校验不通过返回 400。密码不匹配、密码 UTF-8 超过 72 字节或身份不可用返回 401，响应无令牌，保留原刷新 Cookie。
3. 成功后清理过期会话，撤销本次请求携带的旧刷新 Cookie 对应的会话。其他终端的独立会话仍然保留。
4. 更新账号的 `login_type`、`last_login_at` 和 `client_id`，未传终端时写入空值。插入 `iam_session` 和首条 `iam_session_token`。以上写入失败时一起回滚。

登录和刷新返回同一结构。`sessionId` 是字符串，`username` 始终为登录名。下面的令牌仅为占位符。

```json
{"sessionId":"42","username":"zhangsan","accessToken":"<访问令牌>","activationRequired":false}
```

刷新令牌只通过 `Set-Cookie` 下发。`CRM_REFRESH` 为 HttpOnly，路径为 `/api/auth`，SameSite 为 Strict，Secure 取决于后端识别到的请求是否安全。Max-Age 为会话剩余时长。

### 轮换双令牌

`POST /api/auth/refresh` · 需 CSRF 和 `CRM_REFRESH` · 200

无需请求体或有效的访问令牌。成功时返回与登录相同的 JSON 和新的刷新 Cookie。保留原 `sessionId` 和绝对到期时间，账号的登录方式和终端信息不变。

| 事务步骤 | 判定与数据库操作 |
| --- | --- |
| 定位会话 | 校验刷新令牌格式，按摘要在 `iam_session_token` 查会话 ID。令牌缺失、格式不符或查无记录时返回 401 |
| 串行续期 | 在 `READ_COMMITTED` 事务中按会话 ID 执行 `FOR UPDATE`。会话已删除或到期时返回 401 |
| 消费旧令牌 | 仅把 `refresh_used=false` 的匹配记录改成 true。更新行数为 0 表示旧令牌已使用，删除整个会话 |
| 校验身份 | 重新检查员工、账号状态及密码哈希。身份不可用时删除会话 |
| 签发令牌 | 插入一条新的令牌记录，旧记录保留到会话删除，以便检测重复使用 |

**失败语义**　上述认证失败均返回 401 并清除刷新 Cookie。重复使用和身份失效分支通过正常返回提交会话删除。数据库异常则回滚本次事务。若续期响应丢失，客户端无法断定旧令牌是否已经消费，不应盲目重试。

### 退出当前会话

`POST /api/auth/logout` · 需 CSRF · 204，无响应体

使用请求中的 `CRM_REFRESH` 摘要定位并删除 `iam_session`，外键级联清理该会话的所有令牌。找不到会话、没有刷新 Cookie 或重复退出时也返回 204，并以 `Max-Age=0` 清除该 Cookie。仅携带 Bearer 无法定位要退出的会话。退出后客户端也应清空本地访问令牌。

## 令牌与撤销边界

- 每个令牌由 32 字节随机数生成，编码为 43 个 URL 安全字符。数据库仅保存 SHA-256 摘要。访问令牌有效期 15 分钟，整个会话最长 7 天，均按 UTC 判断。
- `BearerAuthenticationFilter` 用访问令牌摘要关联令牌、会话、账号、员工，要求两个到期时间均未到且身份有效。刷新只消费刷新令牌，旧访问令牌可在自身和会话有效期内继续使用。
- 账号改名、重新设密、状态变更和员工从在职转为非在职会撤销该账号全部会话。角色调整后，组织接口会在下次请求时重新计算权限。

## 验收场景

| 操作 | 预期结果 |
| --- | --- |
| 同一员工先用邮箱登录，再携带该 Cookie 用账号登录 | 两次返回同一登录名，第二次创建新会话，第一次的访问令牌失效 |
| 续期成功后用旧刷新令牌再次续期 | 第二次返回 401，同一会话刚签发的访问令牌也无法再使用 |
| 账号在两个浏览器分别登录，只退出其中一个 | 退出的浏览器失去访问能力，另一个仍可访问 |
| 业务请求因权限不足返回 403 | 客户端提示权限不足，避免触发刷新循环 |

实现入口见 [AuthController](../src/main/java/com/crm/auth/AuthController.java)、[AuthSessions](../src/main/java/com/crm/auth/AuthSessions.java) 和 [SecurityConfig](../src/main/java/com/crm/config/SecurityConfig.java)。
