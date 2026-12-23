# CRM 后端自动部署

每次推送到 main 触发一次 [CRM backend](../.github/workflows/backend.yml)。同一次推送包含多个提交时，部署该推送的最后一个提交。也可在 Actions 页面选择 main 手动运行。构建需要 Java 21，三组集成测试在运行器的 MySQL 8.4 临时库中执行。只有测试通过的 JAR 才会进入部署任务。运行器发送短期下载链接，服务器从 GitHub 的构建产物存储并行分段拉取文件并检查摘要。分片超时或连接中断时，接收器会在总时限内从已下载位置重试。部署任务显示分段下载进度，只有最终回执与提交号、文件摘要都相符才会通过。较旧的提交不能覆盖当前 main。

## 发布边界

- 只重建 /opt/crm-organization 下的 Compose app 服务。环境文件和前端保持原样。应用启动时 Flyway 连接现有数据库执行迁移。JAR 回退不会撤销数据库变更，发布前要验证旧版本兼容性，并备份数据库。
- 服务器从 GitHub 的公钥地址验证短期 OIDC 凭证，核对仓库 ID、所有者 ID、工作流路径、分支、事件和运行器类型。凭证的 audience 绑定本次 JAR 的 SHA-256。无需在仓库中配置 SSH 私钥。请限制 main 的写入权，能修改该分支的人也可以发布后端。
- 服务器通过 GitHub API 再次检查远程 main 头部提交，用文件锁串行安装。单实例重启期间有短暂中断。检查 /api/auth/csrf 响应和容器内 JAR 摘要，通过后更新 REVISION 和 SHA256SUMS。启动或检查失败时恢复 rollback/actions 中的上一份 JAR 并重新检查，工作流仍会报告失败。
- 在服务器目录可用 cat REVISION、sha256sum -c SHA256SUMS 及 sudo docker compose ps 核对版本。部署日志用 sudo journalctl -u 'crm-deploy@*' --since '15 min ago' 查询。业务回退请在 main 上提交 revert，让旧代码重新走测试和发布。

## 首次接管已有数据库

推送 main 会触发部署。首次发布前，先暂停写入、备份并验证恢复，在副本上演练。检查实际连接的主机、库名、表结构、约束、视图、触发器和初始化数据。已存在 `flyway_schema_history` 的库按历史记录升级，无需重新登记。

对尚无历史表的非空库，默认禁止自动登记。用 Flyway CLI 配置目标库的 `FLYWAY_URL`、`FLYWAY_USER`、`FLYWAY_PASSWORD`，确认版本后仅执行对应的一条命令。

- 与 [V1](../src/main/resources/db/migration/V1__init_organization.sql) 一致的旧库（提交 `1d9874f`，16 张业务表、7 个权限点）执行 `flyway -baselineVersion=1 baseline`。新版启动时执行 V2，已启用且有密码的旧账号以最后更新时间近似记录激活时间。
- 已按原全量脚本 `cd54b6d` 初始化且确认已具备 [V2](../src/main/resources/db/migration/V2__employee_accounts_and_config.sql) 全部结构与数据的库执行 `flyway -baselineVersion=2 baseline`。此操作会跳过 V1 与 V2。
- 表数仅供初筛。若介于两个版本之间或存在其他差异，先在副本上核对并补齐差异。MySQL DDL 可能隐式提交，失败时先检查实际结构和历史表。

空库直接启动。生产环境可通过 `SPRING_FLYWAY_USER` 和 `SPRING_FLYWAY_PASSWORD` 单独配置迁移账号。更新服务器上的安装脚本后，迁移 SQL 随 JAR 一起校验。

## 服务器配置

ops/install.sh 只在首次配置或受信任的部署脚本变更时由管理员审查后手工执行。常规工作流不能替换服务器上的部署程序。现有 Ubuntu 主机已提供 Docker Compose、curl、sudo、Python 3、python3-jwt、python3-cryptography 以及 Nginx。安装前核对固定目录、Compose 服务名、证书位置、仓库身份及 Nginx 监听方式。

主机的 80 端口已有 TLS 分流到 127.0.0.1:8443，使用 PROXY 协议。独立的 crm-deploy.internal 虚拟主机只转发 /backend 的 POST。客户端按 IP 校验 TLS 证书。Nginx 通过本机 Unix 套接字按需启动部署接收进程。该进程使用无登录权限的 crm-deploy 用户，sudo 只允许调用参数受限的安装脚本。停用自动部署时，先在 GitHub Actions 禁用工作流，再停止 crm-deploy.socket 并移除专用虚拟主机配置。
