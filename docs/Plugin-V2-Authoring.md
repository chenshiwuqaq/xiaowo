# 栖迟站内插件 V2 · 作者与运维指南

网页和 Windows 1.0.0-rc.7 共用 API 2。Windows 需要在线云端账号。未带 schemaVersion 的 JS 和 MCP 包、提示词、XW/1 和个人 MCP 地址继续沿用原入口。

## 用 CSV 验证第一次发布

1. 复制 [CSV 示例目录](../MyNote/src/main/resources/platform/csv-import)，把 manifest.json 的 id 改成 my-csv，修改名称，版本使用 1.0.0。保留原始行的 CSV 导入只需要清单和 pages/files.json，不需要服务。
2. 将目录里的文件直接压为 ZIP。在示例目录执行 `Compress-Archive -Path manifest.json,pages -DestinationPath ..\my-csv.zip`。根目录须包含 manifest.json，允许 index.js、pages/ 和 tools/ 中的 JSON，文件名只用英文字母、数字、下划线和短横线。文本用 UTF-8，压缩前后均不超过 512 KiB。
3. 在「插件市场 → 我的创作 → 站内插件 V2」选择 ZIP。校验通过后核对权限、工具、页面映射与 SHA-256 摘要，保存私有版本，自己安装。包内未引用的文件、未知必需权限和超过宿主版本的包会被拒绝。
4. 从「已安装」打开，选择 CSV，勾选后预览。首次测试先取消一次，确认没有新增笔记。再选择目标目录并确认保存。重复导入会提示已有笔记，选择另存才会再写入。
5. 从「我的创作」公开发布。插件身份由作者和 id 共同决定。升级必须提高版本号。用户可在管理菜单选择版本，检查权限、服务和受影响的依赖后再切换。下架会阻止新安装，已安装者仍可使用。紧急停用见下文。

## 页面和工具

参考 [QQ 文件](../MyNote/src/main/resources/platform/qq-files) 和 [只读邮箱](../MyNote/src/main/resources/platform/qq-mail)。清单须有 schemaVersion 2、minHostApi 2、id、name、description、version、permissions。pages 以稳定 ID 指向包内页面文件。

| entries.surface | context | 用户操作 |
| --- | --- | --- |
| library | none | 网页安装后打开全站浮窗，也可从「已安装」或「AI 助手 → 插件」打开，空笔记库可用 |
| toolbar | note 或 multiple | 从笔记助手的插件页打开 |
| selection | selection | 有非空选区时可用 |
| workflow | none | 在快捷工作流中添加「调用插件 → 选择文字」 |

入口只决定显示条件。页面不接收笔记全文、选区、令牌或文件路径。通用组件只渲染文本，禁止 HTML、脚本、作者自定义请求和跳转地址。

网页为每个已启用的 V2 插件提供一个可拖动浮窗，同一页面的重复入口会合并。需要跨页面保留的页面应声明 library 入口。切换笔记或离开书写页时，依赖笔记上下文的入口退出，工作流选择仍在专用确认界面完成。点「−」保留状态，点「＋」展开。开关状态随网站账号同步，刷新网页或下次登录时会收起恢复已开启的独立浮窗。点「×」关闭后不再恢复，服务绑定仍保留。退出网站会停止当前页面的提醒。

QQ 邮箱使用已登记的 qq-mail-reader 服务和 list 工具。用户在 QQ 邮箱官网生成授权码，回到浮窗填写 QQ 号或完整 QQ 邮箱地址和授权码。首次连接默认勾选「记住账号」，取消后仅维持约 10 分钟的临时连接。选中时验证通过后服务器加密保存账号和授权码，每个服务绑定记住一个默认账号。其他设备登录网站后可自动连接。短会话过期后自动续连，授权被拒绝时停止自动尝试。打开「账号与权限 → 断开并忘记账号」会删除绑定并断开通过该绑定建立的各设备连接。停用清除开启状态，卸载或重新安装版本还会删除已记住的账号。忘记绑定不会撤销 QQ 邮箱官网签发的授权码。

浮窗在收件箱、正文、保存预览和收起期间每 30 秒检查一次首页摘要。首屏建立基线，后续按邮件 UID 标记新邮件。默认弹出站内提示，可勾选自动展开。该提醒仅适用于此连接器。关闭网站后没有后台推送。

凭据由站内连接器显式启用 canRemember 后才可保存。当前只支持 QQ 邮箱。插件包无法声明这个权限。服务器以 AES-GCM 加密，密文包含用户、插件安装、绑定、服务和随机记录标识，读取时逐项核对。数据库沿用 mn_plugin_argument 的 :v2:login: 保留键，浮窗开关使用 :v2:window。客户端只收到脱敏标签和标识。更换主密钥前需迁移密文，否则要重新连接。

- files 使用 accept 声明本机文本扩展名，documents 支持 docx、pptx。files.select 授予本次用户勾选的文件。files.parse 可放在 optionalPermissions，关闭解析时仍可处理文本。文本每份 512 KiB，文档每份 4 MiB，单批 40 份合计 24 MiB。文档经单独确认后发送给栖迟，内存中提取文字，不创建下载链接。暂不支持 PDF、加密文档或图像识别。
- list 指定 tool、items、key、label、可选 subtitle、pageSize、detail。输入为 page，输出含 total 和 items 所指定的数组。搜索仅过滤当前页。detail 用 argument 接收所选行的 key 值，body 指定文本字段。列表和详情须属于同一连接。
- form 根据工具 input 中的 properties 生成输入表单，body 映射结果文本。普通表单不得收集密码或授权码。服务表单发送前会显示接收方和输入值。
- actions 支持 notes.previewCreate 和 notes.previewAppend，分别申请 notes.create、notes.append。from 取文件页面 ID 或详情、表单工具 ID。只在用户确认后调用站内保存接口。追加按目标版本校验，版本冲突须重新预览。
- workflow.select 仅允许用户逐次选择、检查并交出正文。平台在执行前暂停，缺账号时原位连接。确认后生成两分钟内有效的单次凭证，限定登录会话、安装版本、账号、消费插件和步骤。只支持工作流内置文字处理，禁止与模型、其他工具或开放变量混用。原始文字不写入工作流结果库。
- tools 最多 32 个。每项声明 id、effect 为 read、schema 指向 tools/ 下的文件。该文件含 description、input、output，后两者使用 [受限对象结构](../MyNote/src/main/java/org/example/mynote/plugin/ext/Arguments.java)。有 connection 的工具仅用于界面，不能公开私有结果。无连接的工具由包内 index.js 的 run(ctx) 处理 ctx.tool 和 ctx.args，返回 text 和可选的 outputs，不能发起请求、保存状态或返回额外界面。仅显式声明 workflow 为 true 的纯处理工具可复用，须在 schema 的 outputs 中开放 text，并逐项列出其他开放字段。变量读取继续使用现有授权机制。

## 独立服务接入

服务由作者独立运维。安装 ZIP 不启动任何进程。运营方先核对域名归属、数据保留、网络出口、凭据处理权限和工具契约，再配置服务。参考 [登记样例](../MyNote/src/main/resources/platform/services.json)。内置只读 IMAP 使用站内适配器，外部运营方使用以下 JSON 约定。

1. 将固定 HTTPS 工具地址加入 XIAOWO_PLUGIN_ENDPOINTS，多个地址用逗号分隔。不能带凭据、查询或片段。不跟随重定向。
2. 在部署环境的 XIAOWO_V2_SERVICES 配置 JSON 数组。每项包含 id、version（正整数）、operator、destination、retention、auth、hint、scopes、contracts、keyEnv。scopes 按工具 ID 登记以 service. 开头的业务权限，contracts 按工具 ID 登记与包内严格一致的 input、output。keyEnv 是服务独享的环境变量名，形如 XIAOWO_SERVICE_KEY_EXAMPLE。使用高熵独立密钥，至少 48 字符，禁止使用站内 JWT 密钥。密钥只配置在主机和接收方。
3. 插件清单 connections 项包含 id、serviceId、version 和 auth，工具 connection 填连接 id。发布或安装时网关以 health 请求检查远端服务，返回 JSON 对象的 version 必须与登记一致。更换地址、运营方或契约会使已有绑定不可用。并行保留旧版时请登记新的服务 ID，旧版继续使用旧 ID。
4. 服务只接收 HTTPS POST，正文形如 `{"tool":"list","args":{"page":1}}`。先用服务专属密钥和固定算法验证 Authorization Bearer JWT 的签名，核对 aud、sub、version、tool、account、exp，按 jti 防重放。签名算法由 JJWT 按密钥字节长度选择，48 至 63 字节为 HS384，64 字节以上为 HS512。凭证 30 秒到期。sub 是安装 UUID，account 是服务返回的私有 UUID 句柄。health 的 sub、account 及 connect 的 account 使用占位符 -。不得只凭句柄访问账号。
5. secretForm 服务可配置 settings 指向已审查的 HTTPS 帮助页。connect 收到 account、secret 后验证并返回 `{"handle":"新生成的 UUID","account":"账号标识"}`。普通调用只返回所声明的 JSON 数据，失效时返回 `{"expired":true}`。revoke 必须使句柄失效。独立服务自身也须在 10 分钟内过期并清理，覆盖主机重启或断网。单次网关请求上限 256 KiB，响应上限 1 MiB，超时 15 秒。
6. oauth 仅用于已获批、支持授权码、S256 PKCE 和 form_post 的提供方。登记 authorize、clientId、callback、scope，将 authorize 也加入地址允许名单，callback 必须为主站 HTTPS 下的 /api/auth/plugin-return。提供方提交回调表单的来源必须与 authorize 同源。浏览器用一次性 state 和安全 Cookie 接收回调，原登录会话在三分钟内完成兑换。服务的 connect 接收 code、verifier、redirectUri，向固定提供方换取令牌并验证账号，返回相同的 handle、account 格式。禁止在日志中记录请求体、回调码、服务返回或令牌。QQ 邮箱仅使用授权码，不显示 OAuth。

## 灰度与回退

- 先部署后端，再分发客户端。允许自动建表时会创建 [增量表](../MyNote/sql/14_plugin_platform.sql)。线上关闭自动迁移时，已有 10、11 号表即可运行。安装授权、操作摘要和笔记 ID 存入 mn_plugin_argument 的 :v2 保留键，普通工具无法使用这些键。后续建表后，新安装使用专表，原安装继续保留旧记录到卸载，保证重试有效。V2 首次访问目录时以已有 root 作者登记打包示例，同版本不会覆盖或重新上架。
- XIAOWO_PLUGIN_V2 默认 root，仅开放给 root。可改为 root,123,456 等白名单、all 或 off，修改后重启。XIAOWO_V2_DISABLED 用逗号分隔需停用的服务 ID。XIAOWO_V2_DOCUMENTS=false 关闭私有解析。连接、回调和选择凭证仅驻留单实例内存，重启后重新连接。没有后台同步或持久保存密码的选项。
- 未完成真实邮箱双账号和真实 OAuth 服务验收前保持灰度。下架有问题的版本后选择已发布的旧版重新授权。停用、版本切换和卸载均使旧页面失效，卸载不会移除已保存的笔记。Windows 修复需递增发行版本。
- 后端回归可在 MyNote 执行 `mvn test -Dtest=PlatformIntegrationTest`。真实验收时分别检查空笔记库、两账号切换、撤销、故障重试、目录选择、断网重试、追加冲突、工作流取消和日志脱敏。只在站内专用表单输入授权码。
