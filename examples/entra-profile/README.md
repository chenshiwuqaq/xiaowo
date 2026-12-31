# Microsoft Entra ID 单租户 OAuth 验收

此插件验证网页和 Windows 发起授权、返回、读取本人资料和断开连接。QQ 邮箱另走 IMAP。验收只申请 Microsoft Graph 的 User.Read 委托权限，不申请邮件、通讯录、写入或离线访问权限。使用专用测试租户和两个授权测试身份。此示例不会随主站自动部署。

## 应用管理员操作

1. 使用有应用注册权限的账号登录 [Microsoft Entra 管理中心](https://entra.microsoft.com/)，选择测试租户。打开「Entra ID → 应用注册 → 新注册」。名称填「栖迟 OAuth 联调」，选择仅当前组织目录中的账户。没有可用的组织租户时，需由有权限的管理员提供测试租户和应用。参考[注册应用](https://learn.microsoft.com/zh-cn/entra/identity-platform/quickstart-register-app)。
2. 添加 **Web** 平台，回调 URI 填 `https://47.121.202.205/api/auth/plugin-return`。两个客户端使用同一个回调。保持隐式授权和公共客户端流关闭。先确认控制台能保存此地址。如果租户不接受 IP，请先为站点配置已验证的域名、证书和同源回调，再同步修改主站、桌面端授权入口及本目录的 callback 配置。参考[重定向规则](https://learn.microsoft.com/zh-cn/entra/identity-platform/reply-url)。
3. 在「API 权限」核对 Microsoft Graph → 委托权限 → User.Read。测试用户须能按租户的同意策略授权。若租户要求管理员同意，由管理员核对后操作。参考 [Graph 本人资料接口](https://learn.microsoft.com/zh-cn/graph/api/user-get?view=graph-rest-1.0)。
4. 在「概述」记录应用程序（客户端）ID、目录（租户）ID。交接这两个非机密 ID 及回调是否登记成功即可。不要传递登录密码、授权码、密钥值或访问令牌。
5. 本例只用于验收。在「证书和密码 → 客户端密码」新建短期测试凭据，直接把**值**存到验收连接器的密钥管理环境 ENTRA_CLIENT_SECRET。不要使用机密 ID。结束后删除该凭据。正式生产接入应按[微软凭据建议](https://learn.microsoft.com/zh-cn/entra/identity-platform/how-to-add-credentials)改为证书或联合凭据。

## 连接器和主站配置

- 在受控的 Python 3.11+ 单实例环境安装 requirements.txt。设置 ENTRA_TENANT_ID、ENTRA_CLIENT_ID 及上述 ENTRA_CLIENT_SECRET。另生成一个独立的随机 32 字节值，编码为 64 个十六进制字符，作为 XIAOWO_SERVICE_KEY_ENTRA，仅保存在连接器与主站的密钥管理环境。不要复用站内 JWT 密钥。不要把这些值打包进 ZIP、终端命令历史或仓库。
- 在本目录运行 `python -B -m unittest` 和 `python -B connector.py`。单进程监听 127.0.0.1:9156。通过自有、已审核的 HTTPS 反向代理将固定路径 /entra 转给该进程。限制请求来源为主站，禁用请求体、授权头和返回值记录。连接器只需出站访问 login.microsoftonline.com 与 graph.microsoft.com。收到授权码后用 [PKCE 授权码流程](https://learn.microsoft.com/zh-cn/entra/identity-platform/v2-oauth2-auth-code-flow)兑换令牌并读取本人 ID 与显示名称。连接器不保存令牌，仅将安装 ID 与显示名称短期保存在内存。断开清理本地句柄，不撤销租户中的应用同意。
- 复制 services.example.json，将 TENANT_ID、CLIENT_ID、destination 和 operator 替换为实际值。将该服务合入主站 XIAOWO_V2_SERVICES 数组，并把 destination、authorize 的两个完整 HTTPS 地址追加到 XIAOWO_PLUGIN_ENDPOINTS，逗号分隔。主站只持有服务独享密钥，不持有 ENTRA_CLIENT_SECRET。保持 XIAOWO_PLUGIN_V2 为 root 加获准的测试用户数字 ID，重启后复核实际开放范围。
- 仅将 plugin 目录内的 manifest.json、pages/ 和 tools/ 压缩为 ZIP。使用「插件市场 → 我的创作 → 站内插件 V2」检查 ZIP，私有安装后验证。若要让第二名测试用户安装，在隔离的测试环境发布并限制灰度范围。测试完成后下架该测试插件，不向全站开放测试租户的凭据或服务。

## 通过条件

| 场景 | 预期 |
| --- | --- |
| 网页和 Windows 分别发起登录 | 在系统浏览器同意，返回后原端显示正确的本人名称，另一端仍需单独授权 |
| 两端并行发起，倒序完成 | 两个回调互不覆盖。拒绝、过期、重复回调、换浏览器或换登录会话不得建立新连接 |
| 切换与撤销 | 切换后丢弃原账号迟到的结果，原账号仍可切回。断开、停用或卸载后旧句柄不可用 |
| QQ 邮箱双用户 | 双方各自通过站内表单连接测试邮箱，读取各自预先准备的不同测试邮件，核对列表、正文、未读状态、保存和权限隔离，再测试同用户双账号切换、断开、过期和重连 |
| 日志检查 | 仅保留状态、耗时、跟踪编号。日志和截图不得含邮箱授权码、OAuth 代码、令牌、邮件或个人资料 |

记录两端版本、环境、时间、每项结果和脱敏跟踪编号。模拟提供方只覆盖协议验证。真实验收完成后再将 XIAOWO_PLUGIN_V2 设为 all 并复核两端普通用户入口。回退时恢复白名单或 off，重启并清除测试连接。
