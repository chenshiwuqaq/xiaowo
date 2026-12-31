# 用 Auth0 Free 验收栖迟 OAuth

网页端和 Windows 端共用一个 Web 应用和同一个服务端回调。使用 Auth0 默认租户域名及邮箱密码测试用户即可，无需微软账号和自定义域名。[免费方案](https://auth0.com/faq)覆盖小规模联调。QQ 邮箱仍单独使用 IMAP。

## 账号所有者操作

1. 用邮箱[注册 Auth0](https://auth0.com/signup)，进入[控制台](https://manage.auth0.com/)。在 Applications → Applications 选择 Create Application，名称填「栖迟 OAuth 联调」，类型选 **Regular Web Applications**。应用由栖迟自行管理，保留第一方应用设置。
2. 打开 Settings，把下面一行完整粘贴到 **Allowed Callback URLs**，点击 Save Changes。确认控制台保存成功。此处使用线上 HTTPS 地址，不要添加通配符、尾斜杠或查询参数。参考[应用设置](https://auth0.com/docs/get-started/applications/application-settings)。

   `https://47.121.202.205/api/auth/plugin-return`

3. 在应用的凭据设置中确认 Token Endpoint Authentication Method 使用 **Client Secret (Post)**，Grant Types 包含 Authorization Code，保持 OpenID Connect 启用。参考[客户端认证](https://auth0.com/docs/get-started/applications/confidential-and-public-applications)。
4. 在 Connections 启用数据库连接，例如 Username-Password-Authentication。在 User Management → Users → Create User 下用该连接创建两名可控的测试用户。使用独立浏览器配置文件或先在 Auth0 注销，避免账号切换时沿用原有单点登录。参考[创建测试用户](https://auth0.com/docs/manage-users/user-accounts/create-users)。
5. 只需提供 Settings 中的 **Domain** 和 **Client ID**，并说明回调是否保存成功。Domain 填租户主机名，不带 https:// 或路径。**Client Secret 只存入连接器服务端密钥环境 AUTH0_CLIENT_SECRET**。不要在聊天、截图、插件包或仓库里放置任何密钥、令牌、密码或授权码。

## 服务端操作

- 本例是独立验收服务，主站发布不会自动启动它。准备 Python 3.11+ 单实例环境，在本目录执行 `python -m pip install -r requirements.txt` 和 `python -B -m unittest`。配置 AUTH0_DOMAIN、AUTH0_CLIENT_ID 和上述 AUTH0_CLIENT_SECRET。另生成独立随机 32 字节的 64 位十六进制字符串作为 XIAOWO_SERVICE_KEY_AUTH0，仅保存在主站和连接器的密钥环境。禁止复用主站登录密钥。
- 用 `python -B connector.py` 启动，单进程监听 127.0.0.1:9156。通过自有、已审核的 HTTPS 代理将 /auth0 转到该端口的 /auth0，仅允许主站访问。不要记录请求体、授权头或返回内容。出站仅需访问指定的 Auth0 默认域名。客户端走授权码、[PKCE](https://auth0.com/docs/get-started/authentication-and-authorization-flow/authorization-code-flow-with-pkce) 和 form_post。连接器调用 /oauth/token 及 /userinfo，仅申请 [openid](https://auth0.com/docs/get-started/apis/scopes/openid-connect-scopes)。连接器用租户与 sub 生成稳定的脱敏账号标识，不持久化原始资料或令牌。插件只显示标识前 12 位，最长保留 10 分钟。断开会清除连接器会话，Auth0 浏览器登录会话独立存在。
- 在设置了 Domain 与 Client ID 的环境中运行 `python -B -X utf8 connector.py --registration https://connector.example.invalid/auth0`，把示例网址换成已审核的真实 HTTPS 地址。确认运营者、数据披露和允许的接收地址正确后，将输出的数组合并进主站 XIAOWO_V2_SERVICES。把 destination 和 authorize 两个完整地址追加到 XIAOWO_PLUGIN_ENDPOINTS，用英文逗号分隔。保留原有配置。主站无需 Auth0 Client Secret。XIAOWO_PLUGIN_V2 仅允许 root 和获准测试用户数字 ID，重启后核对。
- 把 plugin 目录内的 manifest.json、pages/ 及 tools/ 压缩为 ZIP，在「插件市场 → 我的创作 → 站内插件 V2」中检查、私有安装。为第二名测试用户开放时只在隔离环境发布，并保持白名单限制。结束后下架测试插件、断开连接，清理测试用户和凭据。

## 通过条件

| 场景 | 预期 |
| --- | --- |
| 网页和 Windows 分别发起登录 | 在系统浏览器同意，返回后原端显示正确的本人识别码，另一端仍需单独授权 |
| 两端并行发起，倒序完成 | 两个回调互不覆盖。拒绝、过期、重复回调、换浏览器或换登录会话不得建立新连接 |
| 切换与撤销 | 切换后丢弃原账号迟到的结果，原账号仍可切回。断开、停用或卸载后旧句柄不可用 |
| QQ 邮箱双用户 | 双方各自通过站内表单连接测试邮箱，读取各自预先准备的不同测试邮件，核对列表、正文、未读状态、保存和权限隔离，再测试同用户双账号切换、断开、过期和重连 |
| 日志检查 | 仅保留状态、耗时、跟踪编号。日志和截图不得含邮箱授权码、OAuth 代码、令牌、邮件或个人资料 |

记录两端版本、环境、时间、每项结果和脱敏跟踪编号。模拟提供方只覆盖协议验证。真实验收完成后再将 XIAOWO_PLUGIN_V2 设为 all 并复核两端普通用户入口。回退时恢复白名单或 off，重启并清除测试连接。
