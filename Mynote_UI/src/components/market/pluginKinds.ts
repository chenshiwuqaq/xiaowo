/**
 * 用户插件的统一说明与示例。
 *
 * 类型由现有数据推导，不单独存储：
 * - 提示词 / XW/1：AI 插件（mn_ai_tool）按 systemPrompt 是否以 #!xw 开头区分；
 * - JavaScript / MCP：扩展版本（mn_ext_release）按 manifest.runtime 区分。
 * 示例内容与项目实现（PLUGINS.md、runtime/README.md、示例插件）保持一致。
 */
export type PluginKind = 'prompt' | 'xw' | 'js' | 'mcp' | 'v2'

export interface PluginExample {
  title: string
  intro?: string
  code: string
  notes: string[]
}

export interface PluginKindInfo {
  id: PluginKind
  label: string
  summary: string
  glossary: { term: string; text: string }[]
  examples: PluginExample[]
}

export const PLUGIN_KINDS: PluginKindInfo[] = [
  {
    id: 'prompt',
    label: '提示词',
    summary: '用系统提示词和用户模板定义一个 AI 工具，运行时调用你在个人设置里配置的模型来理解笔记或选区。',
    glossary: [
      { term: 'toolId', text: '账号内唯一的插件标识，字母或数字开头，可用字母、数字、下划线、中划线，1~64 位，保存后不可修改' },
      { term: 'name / description', text: '显示名称与一句话说明' },
      { term: 'systemPrompt', text: '给模型的角色、规则和约束' },
      { term: 'userTemplate', text: '交给模型的任务，可用 {{note}} 处理后的笔记上下文（长文可能截断）、{{selection}} 选区、{{siblings}} 同目录摘要、{{title}} 标题' },
      { term: 'insertable', text: '是否允许把结果一键插入正文' },
      { term: '启用', text: '保存后到「个人设置 → 笔记类型」按笔记类型开启，再在笔记的 AI 助手 → 插件里运行；需要先在个人设置配置模型' },
    ],
    examples: [
      {
        title: '提示词插件示例（JSON）',
        intro: '把一个审稿规则固定成工具：填好下面几个字段保存即可，不需要写代码。',
        code: `{
  "toolId": "poetry-check",
  "name": "格律检查",
  "description": "检查选中诗句的平仄与押韵，指出问题并给出改法",
  "systemPrompt": "你是古典诗词格律专家。只检查平仄、押韵与对仗，不评价意境，不擅自改诗。发现不合律的地方，要指出具体字句并给出修改建议。",
  "userTemplate": "请检查下面这段文字的格律：{{selection}}",
  "insertable": true
}`,
        notes: [
          'toolId：账号内唯一的插件标识，保存后不可修改。',
          'systemPrompt：给模型的角色和规则，决定这个插件做什么、不做什么。',
          'userTemplate：每次运行交给模型的任务；{{selection}} 会被替换成当前选区，{{note}}、{{siblings}}、{{title}} 同理。',
          'insertable：为 true 时，助手结果旁会出现「插入正文」按钮。',
          '保存后到「个人设置 → 笔记类型」为对应笔记类型开启，再在笔记的 AI 助手 → 插件里运行。',
        ],
      },
    ],
  },
  {
    id: 'xw',
    label: '快捷工作流',
    summary: '用可视化步骤整理笔记。选择摘录、去空行、去重、添加标题，预览后再插入。支持导入旧版 XW/1。',
    glossary: [
      { term: '起点', text: '选择当前选区、笔记内容、运行时输入或已安装插件的开放字段' },
      { term: '整理', text: '按顺序添加筛选、去重、排序和标题。每一步都能选择前面步骤的结果' },
      { term: '调用插件', text: '为提示词、JavaScript 或已连接的工具绑定参数。外发放在最后，确认后才发送' },
      { term: '试运行', text: '本地步骤可用示例选区预览。涉及模型或连接时，保存后到笔记页选择运行范围' },
      { term: '兼容导入', text: '旧版 XW/1 保留原文和回退入口。旧执行路径不允许混用 AI 与飞书' },
    ],
    examples: [
      {
        title: 'XW/1 脚本示例（会议行动清单）',
        intro: '从当前笔记里提取未完成的待办，去重后保留前 10 条，并加一个标题。',
        code: `#!xw/1
tasks
trim
unique
take 10
heading ## 行动清单`,
        notes: [
          '第 1 行 #!xw/1：固定头部，表示这是 XW/1 脚本。',
          '第 2 行 tasks：数据源，提取 Markdown 中未勾选的待办（- [ ] ...）；也可以换成 note、selection、outline、references、knowledge。',
          '第 3 行 trim：去掉每行首尾空白和空行。',
          '第 4 行 unique：按整行去重。',
          '第 5 行 take 10：只保留前 10 行。',
          '第 6 行 heading ## 行动清单：在结果开头添加一行标题。',
          '需要模型处理时加一行 ai 指令（最多一次）；feishu 只能放在最后，并且发送前会先让你预览确认。',
        ],
      },
    ],
  },
  {
    id:'v2',label:'站内插件 V2',
    summary:'上传 ZIP 进行校验和预览。页面只接受标准组件，工具使用已审核的服务或受限 JavaScript。',
    glossary:[{term:'manifest.json',text:'声明版本、权限、入口和页面路径'},{term:'pages / tools',text:'分别存放页面和工具契约 JSON'}],
    examples:[{title:'CSV 导入',code:`manifest.json
{"schemaVersion":2,"minHostApi":2,"id":"my-csv","name":"CSV 导入","description":"本机预览","version":"1.0.0",
"entries":[{"surface":"library","page":"files","context":"none"}],"pages":{"files":"pages/files.json"},
"permissions":["files.select","notes.create"],"actions":[{"id":"save","type":"notes.previewCreate","from":"files"}]}

pages/files.json
{"type":"files","title":"导入 CSV","accept":["csv"]}`,notes:['将上述两个文件按路径打包，解压后上限 512 KiB。','可从市场下载完整示例，修改 ID 和版本后再上传。']}]
  },
  {
    id: 'js',
    label: 'JavaScript 插件',
    summary: '上传 ZIP（根目录 manifest.json + index.js），用受限 JavaScript 的 run(ctx) 读取笔记或选区、处理并返回文本或表格。',
    glossary: [
      { term: 'manifest.json', text: '插件清单：id、name、description、version、runtime: "js"、permissions、tools（1~32 个，带 inputSchema）' },
      { term: 'permissions', text: '可用能力：note.read 读当前笔记 / selection.read 读选区 / storage 读写插件独立存储 / network 经过确认联网 / ui 显示表格' },
      { term: 'index.js', text: '唯一入口 function run(ctx)，只允许受限语法（不支持 import、require、类、正则、异步、DOM 等）' },
      { term: 'ctx', text: 'args 已校验参数 / note 笔记 title 与 content / selection 选区 / storage 存储 / response 联网请求返回的结果' },
      { term: '返回值', text: '{ text } 为文本结果；可选 ui 表格（最多 20 列 200 行）、storage 持久化，或 request 发起一次待确认的联网请求' },
      { term: '打包', text: 'ZIP 根目录只有 manifest.json 与 index.js，压缩前后均不超过 512 KiB；后端需要 Node.js 22.18+' },
    ],
    examples: [
      {
        title: 'manifest.json',
        intro: '声明插件身份、可用权限和对外暴露的工具及参数。',
        code: `{
  "id": "word-count",
  "name": "术语频次",
  "description": "在本机区分大小写，统计当前笔记的术语出现次数和命中行数。",
  "version": "1.0.0",
  "runtime": "js",
  "permissions": ["note.read", "ui"],
  "tools": [{
    "name": "count",
    "description": "统计指定术语在当前笔记中的非重叠出现次数及命中行数",
    "inputSchema": {
      "type": "object",
      "properties": { "term": { "type": "string", "description": "要查询的术语" } },
      "required": ["term"]
    }
  }]
}`,
        notes: [
          'id 以小写字母开头，只用小写字母、数字、短横线或下划线；version 使用 1.0.0 格式，同一版本不能重复上传。',
          'permissions 只申请用得到的能力；联网还需要在清单里填写 endpoint，且该地址要在部署端白名单中。',
          'tools 声明 1~32 个工具；模型和手动运行都会按 inputSchema 校验参数。',
          '把 manifest.json 和 index.js 直接放在 ZIP 根目录，压缩前后都别超过 512 KiB。',
        ],
      },
      {
        title: 'index.js',
        intro: '实现 run(ctx)：读取笔记、计算后返回文本和一张表格。',
        code: `function run(ctx) {
  const term = ctx.args.term.trim();
  if (!term) return { text: "请提供要统计的术语" };
  const body = ctx.note.content || "";
  const hits = body.split(term).length - 1;
  const lines = body.split("\\n").filter(line => line.includes(term)).length;
  return {
    text: "「" + term + "」共出现 " + hits + " 次，分布在 " + lines + " 行。",
    ui: {
      title: "全文统计",
      columns: ["术语", "次数", "命中行数"],
      rows: [[term, String(hits), String(lines)]]
    }
  };
}`,
        notes: [
          'run(ctx) 是唯一入口，每次运行都在独立子进程中执行，并受步数和内存限制。',
          'ctx.args 已按 inputSchema 校验；ctx.note 需要 note.read 权限，ctx.selection 需要 selection.read 权限。',
          '返回 text 作为文本结果；ui 是宿主渲染的表格；要保存数据可返回 storage 对象；联网返回 request，由用户预览确认后再执行。',
          '不支持 require、import、类、解构、正则字面量、while、传统 for、异步、DOM 或 Node.js API；复杂需求请改用 MCP 服务。',
        ],
      },
    ],
  },
  {
    id: 'mcp',
    label: 'MCP 工具',
    summary: '连接你自己部署的 MCP 服务（Streamable HTTP），把它提供的工具接入栖迟。公开包只保存工具定义，个人地址单独绑定，逻辑运行在你的服务里。',
    glossary: [
      { term: 'endpoint', text: '你的 MCP 服务地址；必须是 HTTPS（本地示例可用 http://127.0.0.1），并加入部署端的 XIAOWO_PLUGIN_ENDPOINTS' },
      { term: 'permissions', text: 'MCP 插件只支持 network 权限' },
      { term: 'tools', text: '创建时从服务端发现并选择 1~32 个工具；工具定义要与服务端一致' },
      { term: '协议', text: '服务需实现 MCP 的 initialize、tools/list、tools/call（Streamable HTTP，JSON-RPC）' },
      { term: '确认', text: '每次调用前都会展示目的地址、工具名和参数，用户确认后才会发出请求' },
    ],
    examples: [
      {
        title: 'MCP 插件清单（JSON）',
        intro: '先部署 MCP 服务，再在开发者中心「连接 MCP」发现工具并选择，最后保存为版本。',
        code: `{
  "id": "writing-count",
  "name": "术语词频（MCP）",
  "description": "调用自建 MCP 服务统计术语在当前笔记中的出现次数",
  "version": "1.0.0",
  "runtime": "mcp",
  "permissions": ["network"],
  "endpoint": "http://127.0.0.1:8765/mcp",
  "tools": [{
    "name": "count_terms",
    "description": "统计指定词语在文本中出现的次数，区分大小写，匹配不重叠。",
    "inputSchema": {
      "type": "object",
      "properties": {
        "text": { "type": "string", "description": "要分析的文本" },
        "term": { "type": "string", "description": "要统计的词语" }
      },
      "required": ["text", "term"]
    }
  }]
}`,
        notes: [
          'endpoint 指向你的服务；仅用于核对服务定义，不要在里面写令牌或密码。',
          'permissions 只能是 ["network"]，地址必须由部署者加入 XIAOWO_PLUGIN_ENDPOINTS 白名单。',
          'tools 由「连接 MCP」向服务端发现后勾选，栖迟会在创建版本时再次核对工具定义。',
          '服务端示例见 MyNote/tools/mcp/writing_server.py（Python 标准库即可）；每次执行前会预览并等待你确认，远程服务行为可能变化，只安装可信来源。',
        ],
      },
    ],
  },
]

export function pluginKindInfo(kind: PluginKind): PluginKindInfo {
  return PLUGIN_KINDS.find((item) => item.id === kind) ?? PLUGIN_KINDS[0]!
}

/** 本地 AI 插件（mn_ai_tool）的类型推导，与后端 Workflow.parse 的判定保持一致。 */
export function kindOfAiPlugin(systemPrompt?: string | null): 'prompt' | 'xw' {
  return systemPrompt === '#!xiaowo/flow-1' || (systemPrompt ?? '').trimStart().startsWith('#!xw') ? 'xw' : 'prompt'
}

/** 旧市场发布条目的类型推导（capabilityLabel 由后端按 systemPrompt 生成）。 */
export function kindOfMarketLabel(label?: string | null): 'prompt' | 'xw' {
  return /^(XW\/1|快捷工作流)/.test(label ?? '') ? 'xw' : 'prompt'
}
