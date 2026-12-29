# 小窝发布

针对 47.121.202.205 的 Ubuntu 22.04 x86_64 环境。复用本机 Nginx 与 MySQL 8，要求系统维护账户可以在本机建库。Java 17 由 Ubuntu 软件源提供，JS 插件运行时独立安装在 /opt/xiaowo/node。

## 从 Windows 工作区发布

使用 JDK 17、Maven、Node.js 22.18+ 和 Python 3.10+。在项目根目录执行。

```powershell
$env:JAVA_HOME = 'D:\jdk-17.0.12\jdk-17.0.12'
python deploy/build.py --offline
python deploy/publish.py --check
```

离线模式使用已安装的 npm 依赖及 Maven 缓存。首次检出或依赖有变动时去掉 --offline。构建运行前端类型检查、Vite 打包和后端单元测试，排除依赖本地开发数据库的 MyNoteApplicationTests。

若本机已配置这台服务器的管理员 SSH 访问并核验过主机密钥，可执行 `python deploy/publish.py --built` 上传当前包，或 `python deploy/publish.py` 完整构建并发布。仅在受信任的管理员电脑上使用，不要把 root 私钥放入仓库或共享构建节点。无需开放 Jenkins 或数据库端口。

若只有控制台访问权限，可用 Workbench 文件管理器将 out/xiaowo.zip 上传到 /root。在云助手中单次执行以下内容，将 HASH 替换为上一步输出的 SHA256。

```bash
echo 'HASH  /root/xiaowo.zip' | sha256sum -c - && python3 -u /root/xiaowo.zip
```

## 运行与恢复

- 后端为 systemd 服务 xiaowo，仅监听 127.0.0.1:18081。上传目录 /var/lib/xiaowo/upload 和配置 /etc/xiaowo.env 独立于发布目录。配置包含密钥，请勿上传、打印或覆盖。
- 第一次创建 xiaowo 库及 xiaowo_app 账号，仅导入知识和文献数据。后续只执行幂等扩展迁移。出现初始化失败时先检查库表和 /opt/xiaowo/initialized，禁止运行会删表的开发初始化脚本。
- 首次安装前准备好 IP 证书，确认证书目录 `/etc/xiaowo-acme/live/47.121.202.205/` 下有 fullchain.pem 和 privkey.pem，检查 `xiaowo-renew.timer`。证书和续签不随应用切换。缺少证书时停止安装。
- 管理员安装包从 `https.conf` 和前端 Nginx 模板生成站点，检查配置后重载。失败时还原旧站点、服务文件和应用链接，复验 HTTPS。Jenkins 只切换应用链接，两条路径共用发布锁。两者均保留对旧邮箱重置接口的封禁。
- 首次配置 Jenkins 时将 receive.py、xiaowo_health.py 一起放入 /root，使用 setup-release.sh。已有环境更新 /usr/local/lib/xiaowo-receive.py、同目录的 xiaowo_health.py 和本机 XiaowoCI 下的 ci.py、xiaowo_health.py。避免重置已有推送记录。
- 在外网用 `python deploy/xiaowo_health.py <完整提交号>` 核对版本、首页、数据库、证书、308 跳转及 ACME 例外。HTTPS 检查不跟随跳转。仅公网检查失败时不自动切换，检查代理、连通性和证书后复验。
- Windows 上用 `python deploy/test_https.py <官方nginx压缩包> <openssl.exe路径>` 测试两个发布入口。测试在回环地址使用临时证书，模拟 systemd 和链接切换，故意返回错误版本来验证回退和配置恢复。

## 旧库一次性升级

仅适用已配置 Jenkins 和 HTTPS 的原版 MySQL 8、ROW 日志实例。勿对已升级的库重复运行。将 upgrade-sync.sh、receive.py、xiaowo_health.py 和 MyNote/sql 下的 12_windows_sync.sql、13_recovery.sql 以 LF 格式置于服务器同一个受保护目录，核对摘要。先用 `bash upgrade-sync.sh rehearse` 验证备份可恢复、旧列摘要不变、版本和新表正确。正式执行 `bash upgrade-sync.sh apply` 会重复演练，备份接收程序与站点，暂停应用后重新备份数据库，再迁移、复核并启动。备份仅保存在服务器 /root/xiaowo-upgrade.*，按运维保留策略管理。

出现异常先检查服务、表结构和备份校验，禁止直接重跑部分完成的迁移。回退应用保留新列和新表。启用严格同步或重置密码后，旧程序不校验版本和失效会话，应暂停写入并修复兼容版本，避免回退到缺少校验的服务。数据库恢复需另行核对迁移后新增数据。严格写入按联调账号逐个开放，客户端仍需手动授权。
