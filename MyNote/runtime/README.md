# 小窝 JavaScript 插件运行环境

## 快速验证

后端所在的机器需要 Node.js 22.18 或更高版本，建议使用仍在维护的版本。将 node 加入服务进程的 PATH，或将环境变量 XIAOWO_NODE 设为可执行文件绝对路径。在 JAR 运行环境也要安装 Node.js 并允许服务创建临时目录和子进程。不需要 npm install。

上传 examples/word-count.zip，授权 note.read 和 ui 后运行 count。笔记输入“海风与海风”，参数 term 填“海风”，应返回 2 次、1 行。此示例本地运行，不需要模型或联网。若修改示例，更新 manifest.json 中的版本，在 word-count 目录内把 manifest.json 和 index.js 两个 UTF-8 文件直接压到 ZIP 根目录。压缩前后总大小均不得超过 512 KiB。

## 数据接口

脚本文件最外层只写同步函数声明，必须包含一个接收单参数的 run(ctx) 函数。每次调用都创建独立进程。ctx 是 JSON 数据，仅读取本次调用的副本。

| 输入字段 | 内容 | 所需权限 |
| --- | --- | --- |
| tool | 当前工具名 | 无 |
| args | 已按清单验证的参数对象 | 无 |
| note | 当前已保存笔记的 title 和 content | note.read |
| selection | 编辑器选区文本 | selection.read |
| storage | 当前安装的存储快照 | storage |
| response | 获批请求返回的 JSON，仅在第二次运行时提供 | network |

函数通常返回含 text 字符串的对象。需要持久化时，同时返回 storage 对象。ui 是由宿主绘制的表格，可包含字符串标题 title，必须有字符串列名数组 columns 和二维字符串数组 rows，最多 20 列、200 行。每行长度必须与列数相同。

以下代码展示两阶段网络请求。清单必须声明 network，指定服务端已允许的 endpoint，参数 schema 须要求字符串 term。若要发送笔记内容，还须声明 note.read。此处的 /count 接口由开发者提供，预期接收 text 和 term，返回包含 count 的 JSON 对象。

    function run(ctx) {
      if (ctx.response === undefined) {
        return { request: {
          method: "POST",
          path: "/count",
          body: { text: ctx.note.content, term: ctx.args.term }
        }};
      }
      return { text: "出现次数 " + String(ctx.response.count) };
    }

返回 request 只提出请求。宿主核对权限、地址及用户确认后才会访问目标，并将结果作为 response 注入新一次执行。同一次调用只允许一个请求。请勿把凭据放入上传的文件中。

## 声明可复用字段

下载 [整理摘录排版示例](examples/reading-layout.zip)，或查看 [清单](examples/reading-layout/manifest.json) 和 [代码](examples/reading-layout/index.js)。在工具的 outputs 数组里声明 key、label、description、type、source 和 open。type 支持 text、number、boolean、list（文本列表）。source 为 text 时读取整段展示文本，其他情况使用返回对象 outputs 下同名的字段。未开放的字段不会进入变量目录。读取私有存储的插件不能开放结果。

在开发者中心进入版本详情，用 {"point":"观察先于解释","excerpt":"保留出处"} 模拟运行。检查 layout 中的两个标题及正文。模拟测试不发送网络请求。旧包依然可以仅返回文本和表格。安装后可在「已安装」绑定工具参数，也可在快捷工作流里分别选择上一步的观点和原始摘录。

## 支持的语法

宿主用 Acorn 8.18.0 解析 JavaScript 源码，再逐个解释允许的语法结点。允许自定义算法，支持的语法和标准库范围如下。

- 顶层具名函数、普通参数、let、const、if、else、for…of、return、条件运算、算术、比较、逻辑和空值合并运算。支持模板字符串、数组、对象、属性读取、局部变量重赋值，以及 JSON 对象和数组元素赋值。
- 数组支持 map、filter、reduce、some、every、find、findIndex、forEach，回调须使用内联同步箭头函数。还支持 join、slice、indexOf、includes、at、reverse、push、pop、shift、sort 和 concat。
- 字符串支持 trim、trimStart、trimEnd、toLowerCase、toUpperCase、startsWith、endsWith、includes、indexOf、slice、substring、split、replace、replaceAll、charAt、at、normalize。
- 支持 JSON.parse、JSON.stringify、Object.keys、Object.values、Object.entries、Object.hasOwn、Array.isArray，常用 Math 函数，以及 String、Number、Boolean、parseInt、parseFloat、encodeURIComponent。
- 不支持 import、require、类、解构、正则字面量、while、传统三段式 for、异步函数、DOM、Node.js API、原型操作或动态执行。若需任意语言、完整第三方库或复杂持久化任务，请将业务逻辑部署为自己的 MCP 服务。

## 限制与部署

脚本最多 131072 个 UTF-16 代码单元。序列化输入上限 1 MiB，输出上限 128 KiB。解释器单次预算 30 万步，包含最终结果检查，输出嵌套最多 24 层。每个后端进程最多同时执行 4 个解释器，子进程数据交换限时 4 秒。V8 老生代堆限制为 48 MiB，进程总内存还包括其他区域。生产部署建议在容器层另外限制 CPU、总内存和进程数。

子进程仅加载受信的解释器和解析器，插件源码始终作为数据通过标准输入传入。解释器只在 JSON 数据和显式支持的操作上执行。解释器运行环境不向插件开放进程、环境变量、文件或网络句柄。网络操作、用户授权和存储由 Java 宿主管理。Node.js 权限参数属于额外约束，不能代替系统级进程隔离。

解析器来自 acorn 8.18.0 的 dist/acorn.js，随应用资源打包为 xw-runtime/acorn.cjs，MIT 许可证见 xw-runtime/LICENSE-acorn.txt。
