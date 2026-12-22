# CRM 后端自动部署

每次推送到 main 触发一次 [CRM backend](../.github/workflows/backend.yml)。同一次推送包含多个提交时，部署该推送的最后一个提交。也可在 Actions 页面选择 main 手动运行。构建需要 Java 21，三组集成测试在运行器的 MySQL 8.4 临时库中执行。只有测试通过的 JAR 才会进入部署任务。运行器发送短期下载链接，服务器从 GitHub 的构建产物存储并行分段拉取文件并检查摘要。分片超时或连接中断时，接收器会在总时限内从已下载位置重试。部署任务显示分段下载进度，只有最终回执与提交号、文件摘要都相符才会通过。较旧的提交不能覆盖当前 main。

## 发布边界

- 只重建 /opt/crm-organization 下的 Compose app 服务。数据库、环境文件和前端保持原样。数据库结构变化时应先确认服务端结构满足新版要求，流水线不会重建数据库。
- 服务器从 GitHub 的公钥地址验证短期 OIDC 凭证，核对仓库 ID、所有者 ID、工作流路径、分支、事件和运行器类型。凭证的 audience 绑定本次 JAR 的 SHA-256。无需在仓库中配置 SSH 私钥。请限制 main 的写入权，能修改该分支的人也可以发布后端。
- 服务器通过 GitHub API 再次检查远程 main 头部提交，用文件锁串行安装。单实例重启期间有短暂中断。检查 /api/auth/csrf 响应和容器内 JAR 摘要，通过后更新 REVISION 和 SHA256SUMS。启动或检查失败时恢复 rollback/actions 中的上一份 JAR 并重新检查，工作流仍会报告失败。
- 在服务器目录可用 cat REVISION、sha256sum -c SHA256SUMS 及 sudo docker compose ps 核对版本。部署日志用 sudo journalctl -u 'crm-deploy@*' --since '15 min ago' 查询。业务回退请在 main 上提交 revert，让旧代码重新走测试和发布。

## 服务器配置

ops/install.sh 只在首次配置或受信任的部署脚本变更时由管理员审查后手工执行。常规工作流不能替换服务器上的部署程序。现有 Ubuntu 主机已提供 Docker Compose、curl、sudo、Python 3、python3-jwt、python3-cryptography 以及 Nginx。安装前核对固定目录、Compose 服务名、证书位置、仓库身份及 Nginx 监听方式。

主机的 80 端口已有 TLS 分流到 127.0.0.1:8443，使用 PROXY 协议。独立的 crm-deploy.internal 虚拟主机只转发 /backend 的 POST。客户端按 IP 校验 TLS 证书。Nginx 通过本机 Unix 套接字按需启动部署接收进程。该进程使用无登录权限的 crm-deploy 用户，sudo 只允许调用参数受限的安装脚本。停用自动部署时，先在 GitHub Actions 禁用工作流，再停止 crm-deploy.socket 并移除专用虚拟主机配置。
