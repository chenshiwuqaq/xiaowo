# 小窝 MCP 词频示例

用一个独立的 Python 服务演示工具发现、发布、安装和调用。示例只绑定到运行小窝后端的同一台机器，正文仅用于计数。它不提供身份验证，适合本机开发。无需安装 Python 第三方依赖。

## 运行

从项目根目录打开两个 PowerShell 窗口。第一个窗口用 Python 3.9 或更高版本启动服务。

```powershell
python MyNote/tools/mcp/writing_server.py
```

在第二个窗口中，先设置后端允许访问的地址，再从同一窗口启动 Spring Boot。若在 IDE 里运行，请将相同的环境变量设在后端运行配置中。下方是本机演示配置，已有配置请保留其他获准地址并用英文逗号分隔。

```powershell
$env:XIAOWO_PLUGIN_ENDPOINTS = 'http://127.0.0.1:8765/mcp'
```

1. 在开发者中心添加 MCP 地址 `http://127.0.0.1:8765/mcp`，发现工具，选中 `count_terms`，填写名称与说明，标识可用 `writing-count`，版本填 `1.0.0`。也可选择下方 ZIP 方式，二者只需一个。
2. 作者发布，使用者在市场选择对应的版本，核对并授权 `network` 后安装。
3. 到「插件市场 → 服务连接」新建并测试个人地址，为已安装版本选择连接。每位使用者单独绑定，切换、重连或撤销后旧确认失效。
4. 在写作助手中运行工具，输入 `text` 为“海岛的风吹过海岛”，`term` 为“海岛”。确认预览中的服务地址和参数后再发送。期望结果为“该词出现 2 次。”。仅手动确认后发送。
5. 在第一个窗口按 Ctrl+C 停止服务。公开定义移除个人地址，保留工具声明，使用时服务仍需可访问。若小窝部署在容器中，127.0.0.1 指向容器本身。

## 上传包

```powershell
python MyNote/tools/mcp/writing_server.py --pack writing-count.zip
```

该命令新建 ZIP 后退出，不会覆盖已有文件。包的根目录只包含 `manifest.json`。保持本机 Python 服务运行，上传时小窝会重新发现远程工具并比对名称、输入和已声明的输出结构。远程定义更新后请重新发现并发布新版本。

## 普通 HTTP 对照

若需测试 JavaScript 网络请求，另将 `http://127.0.0.1:8765/count` 加入允许列表，作为 JS 插件的 endpoint，并声明 network 权限。示例 HTTP 接口只接受 JSON POST。

```javascript
function run(ctx) {
  if (ctx.response === undefined) {
    return {request: {method: "POST", body: {text: ctx.args.text, term: ctx.args.term}}}
  }
  return {text: "出现次数 " + ctx.response.count}
}
```

HTTP 模式支持 GET 与 POST。省略 path 即访问插件声明的 endpoint，指定 path 时须使用同一站点的绝对路径，解析后的地址必须与安装时授权的 endpoint 完全一致。只接收 JSON，HTTP 204 响应映射为 null。

## 互操作范围

- MCP 客户端使用 [Streamable HTTP](https://modelcontextprotocol.io/specification/2025-11-25/basic/transports) 与 JSON-RPC 2.0。协商 2025-11-25、2025-06-18 或 2025-03-26，支持 JSON 与 SSE 响应、分页发现和工具调用。每次发现或执行均独立初始化，会话结束时尝试 DELETE。已有会话返回 HTTP 404 时重新协商一次。超时后请核对远端结果再决定是否重试。
- 只开放工具调用，不包含 stdio、旧版独立 SSE 通道、OAuth、回调采样、资源订阅或断线续传。部署端应只加入适合当前使用者的服务。使用 HTTPS 完整地址，避免在地址中放置凭据。HTTP 例外只允许显式列入的 127.0.0.1，禁止重定向、查询参数和 URL 片段。
- 每次交互请求上限 256 KiB、响应上限 1 MiB，返回 JSON 嵌套最多 64 层。一次操作预算 20 秒，关闭会话另留 2 秒。发现最多 8 页、128 个工具，单个插件可发布最多 32 个工具，参数须满足小窝支持的 JSON Schema 子集。
