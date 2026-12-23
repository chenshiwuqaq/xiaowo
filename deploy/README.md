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
- 网页切换前执行数据库查询，切换后检查反向代理和首页内容。启动或站点检查失败时恢复原配置及先前版本，数据库变更单独保留。查看状态可用 systemctl status xiaowo，查看近期日志可用 journalctl -u xiaowo -n 60。
- IP 的 HTTP 站点仅用于试用。接入 HTTPS 前不要填写真实模型密钥或存放私密笔记。公网禁用了仅靠邮箱与账号重置密码的接口。MCP 外部服务默认不授权，按 PLUGINS.md 为可信端点配置白名单。
