<p align="center">
  <img src="docs/xiaowo.svg" width="100%" alt="小窝笔记 · 给灵感一个家，给写作一套自己的工具。">
</p>

# 小窝笔记 · Xiaowo

**一个可以自己写插件、也能把插件分享给别人的 Markdown 写作空间。** 写论文时，给当前笔记找参考文献。改小说时，统计反复出现的词。开完会，把散落在记录里的待办整理好，确认后发到飞书。

[打开小窝](https://47.121.202.205/) · [体验第一个插件](#试试海风出现了几次) · [开发插件](PLUGINS.md) · [接入 MCP](MyNote/tools/mcp/README.md) · [本地运行](#本地运行)

## Windows 客户端

[Windows 客户端源码](Mynote_UI/src-tauri/)和[桌面界面](Mynote_UI/desktop/)与网页端在同一仓库维护。客户端支持离线写作和加密本地存储。当前为内测版，正式安装包尚未发布。见[验收记录](docs/Windows-1.0-Acceptance.md)。

## 试试「海风」出现了几次

写完一段话，感觉某个词用得太多了。你可以让小窝直接数一数。**这个例子不需要调用大模型。**

1. 下载 [术语频次插件](MyNote/runtime/examples/word-count.zip)，在「插件市场 → 开发者中心 → 我的插件」选择 JavaScript 类型并上传 ZIP，然后在「我的插件」里查看权限并安装。
2. 新建笔记，写下这段话并保存。

   > 海风吹过晒网架，院子里响起一阵细碎的铃声。阿婆说，等海风停了，船就回来了。

3. 在「AI 助手 → 插件」打开「术语频次」，输入 `海风`。结果表会显示 **2 次**。

如果你已经接入支持工具调用的模型，也可以在「委托写作助手」里勾选这个工具，试着问：

> 统计这段里“海风”出现的次数。保留第一处，给第二处想两个不同的写法，别改动阿婆说话的语气。

插件负责计数，模型给出改写建议。最后用哪一句，由你决定。

## 从第一行字到交稿

| 我正在做什么 | 小窝能帮什么忙 |
| --- | --- |
| 写论文，准备补一条引用 | 结合当前笔记检索本地文献库和联网结果，把选中的文献绑定到笔记，回头还能找到出处。 |
| 写长篇，想看看章节安排 | 从 Markdown 标题提取分层大纲，跳过代码块里的标题。用文件夹和标签整理章节、人物和素材。 |
| 整理会议记录 | 按原文顺序汇总未勾选的待办。配置好飞书群机器人后，先预览群名与正文，再确认发送。 |
| 想每天写一点 | 在首页查看字数趋势和写作热力图。编辑器自动保存，也支持导入 Markdown、TXT 和批量导出。 |

## 把自己的写作方法做成插件

你可以把常用的审稿要求写成提示词，也可以给助手一段能执行的代码，或让它调用你维护的服务。

| 扩展方式 | 适合做什么 | 从这里开始 |
| --- | --- | --- |
| 提示词与快捷工作流 | 固定审稿标准、整理提纲、生成行动清单 | [行动清单示例](Mynote_UI/src/plugins/agenda.json) |
| JavaScript 插件 | 读取选区、统计术语、按自定义规则生成表格 | [示例源码](MyNote/runtime/examples/word-count/index.js) · [SDK 与运行限制](MyNote/runtime/README.md) |
| MCP 工具 | 连接已有的 Python、Java 服务或团队工具 | [示例服务](MyNote/tools/mcp/writing_server.py) · [接入步骤](MyNote/tools/mcp/README.md) |

在「插件市场」试用「整理读书摘录」，无需模型即可去重、加标题和预览。提示词还可插入已安装插件在当前笔记上的开放结果。详见[插件指南](PLUGINS.md)。

JavaScript 插件由独立进程中的受限解释器运行。MCP 服务由作者或团队自行部署，需要先加入服务端允许列表，安装后在「服务连接」绑定个人地址，调用前核对目标地址和参数并确认。

在开发者中心上传版本后，先自己试用。公开发布后，其他人可以在市场里找到它、检查源码和权限，再决定是否安装。想做第二个插件？从修改 [计数逻辑](MyNote/runtime/examples/word-count/index.js) 和 [版本声明](MyNote/runtime/examples/word-count/manifest.json) 开始。

## 本地运行

需要 JDK 17、Maven 3.9、MySQL 8 和 Node.js 22.18+（建议 22.x）。前端使用 Vue 3、TypeScript 和 Vditor，后端使用 Spring Boot 和 JPA。

1. **初始化数据库。** 仅在全新、空的 MySQL 实例中依次执行 [基础表](MyNote/sql/01_schema.sql)、[插件市场](MyNote/sql/08_market.sql)、[扩展表](MyNote/sql/10_extensions.sql) 和 [组合与授权表](MyNote/sql/11_plugin_composition.sql)。默认库名为 `newnote`。需要示例素材时可再导入 [知识卡片](MyNote/sql/03_seed_knowledge.sql) 和 [参考文献](MyNote/sql/04_seed_reference.sql)。

   **已有数据请勿重跑初始化脚本。** 基础脚本会删表，示例素材脚本会清空对应表。

2. **启动后端。** 设置环境变量 `MYNOTE_DB_USER`、`MYNOTE_DB_PASSWORD`、`MYNOTE_JWT_SECRET`、`MYNOTE_AES_KEY`。后两项使用各自独立、固定保存的随机密钥，JWT 密钥至少 32 字节。不要提交密钥。然后在项目根目录执行：

   ```sh
   cd MyNote
   mvn spring-boot:run
   ```

3. **启动前端。** 另开一个终端，从项目根目录执行：

   ```sh
   cd Mynote_UI
   npm ci
   node -e "require('node:fs').cpSync('node_modules/vditor/dist','public/vditor/dist',{recursive:true})"
   npm run dev
   ```

4. 打开 [本地小窝](http://127.0.0.1:5173/)，注册账号。要使用 AI 对话和工具委托，再到个人设置配置模型。

[插件作者指南](PLUGINS.md) · [自动发布操作说明](DEPLOY.md) · [服务器部署与恢复](deploy/README.md)

## 维护者与许可证

小窝笔记由 [@chenshiwuqaq](https://github.com/chenshiwuqaq) 维护。项目原创代码采用 [MIT 许可证](LICENSE)，允许使用、修改、商用和分发，分发时须保留版权及许可声明。第三方组件和字体沿用各自的许可证。
