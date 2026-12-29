# 小窝笔记 · Xiaowo

小窝是一款可以自己部署的 Markdown 笔记应用。写随笔、整理读书摘录或准备论文时，可以在正文旁边向 AI 提问，也可以把常用的写作步骤做成插件。

[在线体验](https://47.121.202.205/) · [下载源码](https://github.com/chenshiwuqaq/xiaowo/archive/refs/heads/master.zip) · [本地部署](#本地部署) · [插件开发](PLUGINS.md)

![书写页中打开《潮水退去以后》，在右侧向本地 Qwen 模型询问修船师傅的采访提纲](docs/screenshots/editor.png)

## 主要功能

- **写作与整理**　用文件夹和标签管理笔记，搜索正文、自动保存、恢复历史版本，可导入 Markdown 或 TXT 文件，也能批量导出。
- **AI 助手**　围绕当前笔记多轮对话，选中段落润色、扩写或缩写，也可以开启 AI 伴写。模型可自行配置。
- **写作看板**　设定每日字数目标，查看写作热力图和字数趋势，从最近编辑或置顶的笔记继续写。
- **插件市场**　安装或分享提示词、快捷工作流和 JavaScript 插件，也能[接入 MCP 工具](MyNote/tools/mcp/README.md)。
- **Windows 客户端**　支持离线写作、加密存储和双向同步。当前为[内测版](docs/Windows-1.0-Acceptance.md)，同步需授权，尚未发布正式安装包。

| 写作看板 | 插件市场 |
| :---: | :---: |
| [![近 120 天写作热力图、字数趋势与置顶笔记](docs/screenshots/dashboard.png)](docs/screenshots/dashboard.png) | [![浏览校对、文献综述和知识卡片等插件](docs/screenshots/market.png)](docs/screenshots/market.png) |

截图来自实际运行的网页端，使用示例账号和数据。首图中的采访提纲由本地 Qwen 模型生成。

## 本地部署

下载并解压源码，准备好 JDK 17、Maven 3.9、MySQL 8 和 Node.js 22.18+。以下命令均从项目根目录开始。

**1. 初始化数据库**

**仅在全新环境执行。第一份脚本会删除 `newnote` 库中的同名表。** 在项目根目录运行 `mysql --default-character-set=utf8mb4 -u root -p`，登录后依次执行以下命令，默认库名为 `newnote`。

```sql
SOURCE MyNote/sql/01_schema.sql
SOURCE MyNote/sql/08_market.sql
SOURCE MyNote/sql/10_extensions.sql
SOURCE MyNote/sql/11_plugin_composition.sql
SOURCE MyNote/sql/12_windows_sync.sql
SOURCE MyNote/sql/13_recovery.sql
```

**2. 启动后端**

在终端中设置四个环境变量，包括数据库账号 `MYNOTE_DB_USER`、密码 `MYNOTE_DB_PASSWORD`，以及 `MYNOTE_JWT_SECRET` 和 `MYNOTE_AES_KEY`。后两项请分别使用独立的随机密钥并妥善保存，JWT 密钥至少 32 字节。默认连接本机 MySQL 的 3306 端口。

```sh
cd MyNote
mvn spring-boot:run
```

**3. 启动前端**

另开一个终端，安装依赖并复制编辑器资源。

```sh
cd Mynote_UI
npm ci
node -e "require('node:fs').cpSync('node_modules/vditor/dist','public/vditor/dist',{recursive:true})"
npm run dev
```

打开 [http://127.0.0.1:5173](http://127.0.0.1:5173/)，注册时设置密保问题，登录后即可写笔记。需要 AI 时，在「设置 → AI 模型」添加模型并检查连接。

[服务器部署与恢复](deploy/README.md) · [Windows 客户端源码](Mynote_UI/src-tauri/) · [维护者 @chenshiwuqaq](https://github.com/chenshiwuqaq) · [MIT 许可证](LICENSE)
