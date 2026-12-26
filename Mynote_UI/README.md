# 小窝笔记 · Web 客户端

[返回项目首页](../README.md) · [开发写作插件](../PLUGINS.md)

## 本地启动

在当前目录运行以下命令。建议使用 Node.js 22.18 以上的 22.x 版本。

```sh
npm ci
node -e "require('node:fs').cpSync('node_modules/vditor/dist','public/vditor/dist',{recursive:true})"
npm run dev
```

浏览器打开 [本地页面](http://127.0.0.1:5173/)。[Vite 配置](vite.config.ts) 将 `/api` 和 `/upload` 转发到本机 8080 端口。登录和保存笔记需要[启动后端](../README.md#本地运行)。

编辑器依赖的语言包、图标和渲染脚本由 Vditor 提供。首次检出或升级 Vditor 后，请执行上面的复制命令。自动发布时由 [build.py](../deploy/build.py) 复制这些资源。

## 改界面时从哪里开始

| 功能 | 入口 |
| --- | --- |
| 写作统计与热力图 | [首页](src/views/HomeView.vue) |
| 笔记组织、导入与导出 | [书写页](src/views/NotesView.vue) |
| Markdown 编辑与图片上传 | [编辑器](src/components/notes/NoteEditor.vue) |
| 对话与工具委托 | [AI 助手](src/components/notes/AiPanel.vue) |
| 统一发现、安装与服务连接 | [插件市场](src/views/MarketView.vue) · [个人管理](src/components/market/PluginLibrary.vue) |
| 提示词、变量和快捷工作流 | [步骤与字段编辑器](src/components/market/SpecEditor.vue) · [运行与授权](src/components/notes/pluginRun.ts) |
| 插件上传、发布与安装 | [开发者中心](src/components/market/DeveloperCenter.vue) |

提交前运行 `npm run build`，检查类型和生产构建。
