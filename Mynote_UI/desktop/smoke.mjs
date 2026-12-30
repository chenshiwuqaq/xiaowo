// Run after the desktop build. Chromium only sees a disposable profile,
// static bundle and a fixture IPC bridge. No account or live server is used.
import { createServer } from 'node:http'
import { readFileSync, mkdtempSync, rmSync } from 'node:fs'
import { spawn } from 'node:child_process'
import { tmpdir } from 'node:os'
import { join, resolve, extname, sep } from 'node:path'
import { fileURLToPath } from 'node:url'
import assert from 'node:assert/strict'
const root = fileURLToPath(new URL('dist/', import.meta.url))
const config = JSON.parse(readFileSync(new URL('../src-tauri/tauri.conf.json', import.meta.url)))
const types = {
  '.css': 'text/css',
  '.js': 'text/javascript',
  '.html': 'text/html',
  '.woff2': 'font/woff2',
  '.woff': 'font/woff',
  '.ttf': 'font/ttf',
}
function fixture() {
  const failures = []
  window.addEventListener('error', (e) => failures.push(e.message))
  window.addEventListener('unhandledrejection', (e) => failures.push(String(e.reason)))
  const fields = {
    title: '离线实验',
    content:
      '薄荷 $x^2$\n\n|甲|乙|\n|--|--|\n|1|2|\n\n~~~js\nconst a=1\n~~~\n\n~~~mermaid\ngraph TD\nA-->B\n~~~\n',
    tagNames: [],
    top: false,
    noteType: 1,
    folderId: '0',
    deleted: false,
  }
  const notes = Array.from({ length: 51 }, (_, i) => ({
    id: i + 1,
    uid: String(i + 1),
    serverId: 900 + i,
    rev: 1,
    title: ['初冬散步随记', '收集一些小小的灵感', '十二月阅读清单'][i] || '随笔' + i,
    modified: Date.now() - i * 86400000,
    fields: { ...fields },
    cloud: 1,
    sync: { kind: 'downloaded', copies: null },
  }))
  const status = {
    name: '小禾',
    conflicts: 0,
    online: false,
    protocol: 0,
    canPush: false,
    pending: 51,
    total: 51,
    downloaded: 51,
    bytes: 0,
    prefs: {},
  }
  const requests = []
  const profile = {
    id: 81,
    username: '小禾',
    account: 'fixture',
    email: 'a@example.invalid',
    guideStep: 0,
    noteTypes: { items: [{ id: 1, name: '测试类型', plugins: ['user:12'], allExtensions: true }] },
  }
  const graph = { id: 7, title: '合成图', diagramType: 'flowchart', code: 'graph TD\nA-->B' }
  const cache = { diagrams: [graph] }
  let inserted
  let reviewed = ''
  window.confirm = (msg) => {
    reviewed = msg
    return true
  }
  const chats = []
  let closeRequested
  let destroyed = false
  let updateChecks = 0
  let installAttempts = 0
  window.__TAURI_INTERNALS__ = {
    metadata: { currentWindow: { label: 'main' } },
    transformCallback: (callback) => {
      closeRequested = callback
      return 1
    },
    async invoke(cmd, { op, q, channel, sessionId, question, noteId, version }) {
      if (cmd === 'check_update') {
        updateChecks++
        return { available: { version: '2.0.0', size: 32000000, notes: '测试更新 · 改进笔记体验' } }
      }
      if (cmd === 'install_update') {
        if (version === '2.0.0') installAttempts++
        throw Error('模拟下载中断')
      }
      if (cmd === 'chat') {
        chats.push({ sessionId, question, noteId })
        channel.onmessage({ delta: '合成回答', sessionId: 1234 })
        return
      }
      if (cmd === 'plugin:window|destroy') destroyed = true
      if (cmd !== 'workspace') return 1
      q = JSON.parse(JSON.stringify(q ?? {}))
      if (op === 'localSpaces') return []
      if (op === 'resume') return { account: 3, session: 'fixture' }
      if (op === 'deskCache') return q.data ? (cache[q.name] = q.data) : cache[q.name]
      if (op === 'logout') return
      if (['register', 'check-account', 'recovery/reset', 'recovery/question', 'login'].includes(op)) {
        requests.push({ op, q })
        if (op === 'recovery/question') return '密保问题是什么？'
        if (op === 'check-account') return true
        if (op === 'login') return { account: 3, session: 'fixture' }
        return
      }
      if (op === 'online') {
        status.online = q.online
        return
      }
      if (op === 'sync' || op === 'missingImages') return []
      if (op === 'prefs') {
        status.prefs = q
        return
      }
      if (op === 'service') {
        requests.push(q)
        if (q.url === '/user/settings') Object.assign(profile, q.data)
        if (q.url === '/user/settings') return structuredClone(profile)
        if (q.url === '/ai/rewrite') return { original: q.data.selection, revised: '清新薄荷' }
        if (q.url === '/ai/notes') {
          const original = q.data.sources[0].content
          return { original, revised: q.data.action === 'chat' ? '综合回答 [1] [2]' : '润色后 ' + original }
        }
        if (q.url === '/user/profile') return structuredClone(profile)
        if (q.url === '/ai/status') return { configured: true, model: 'fixture' }
        if (q.url === '/ai/tools')
          return [
            { id: 'user:12', origin: 'user', name: '整理读书摘录', renderType: 'text', insertable: true },
            { id: 'ext:17:review', name: '联网测试', outbound: true, renderType: 'text',
              inputSchema: { type: 'object', required: ['text'], properties: { text: { type: 'string' } } } },
          ]
        if (q.url === '/ai/tools/run')
          return {
            toolId: 'user:12',
            renderType: 'text',
            data: { text: '## 读书摘录\n- 薄荷', insertable: true },
          }
        if (q.url === '/market/list') return { list: [], total: 0 }
        if (q.url === '/market/rankings') return { byUse: [], byLike: [], byComment: [] }
        return []
      }
      if (op === 'status') return structuredClone(status)
      if (op === 'list') return structuredClone(notes.filter(n => n.title.includes(q.term || '')).slice(q.offset, q.offset + 51))
      if (op === 'home')
        return { recent: notes.slice(0, 3), pinned: notes.slice(1, 2), estimate: 8, stats: null }
      if (op === 'get') return structuredClone(notes[q.id - 1])
      if (op === 'save') {
        if (q.source === 'ai') inserted = q
        const n = notes[q.id - 1]
        n.rev++
        n.fields = q.fields
        return structuredClone(n)
      }
      throw Error(op)
    },
  }
  window.addEventListener('load', async () => {
    const wait = (ms) => new Promise((r) => setTimeout(r, ms))
    const shot = new URL(location.href).searchParams.get('shot')
    const stop = (page) => {
      if (shot !== page) return false
      document.title = JSON.stringify({ checks: { preview: true }, failures })
      return true
    }
    const check = (selector) => !!document.querySelector('.editor ' + selector)
    const click = (label) =>
      [...document.querySelectorAll('.rail button,aside button')]
        .find((b) => b.innerText.trim() === label)
        .click()
    for (let i = 0; i < 120 && !document.querySelector('.home .row'); i++) await wait(50)
    if (stop('home')) return
    const prompt = document.querySelector('.update-notice')
    const updatePrompt = updateChecks === 1 && prompt?.innerText.includes('2.0.0') && installAttempts === 0
    prompt?.querySelector('button')?.click()
    const homePage =
      !!document.querySelector('.home') &&
      !document.querySelector('.overlay') &&
      document.querySelectorAll('.rail button:not(.sign-out)').length === 4
    click('笔记')
    await wait(150)
    for (let i = 0; i < 100 && !check('.language-mermaid svg'); i++) await wait(60)
    const checks = {
      updatePrompt,
      homePage,
      table: check('table'),
      math: check('.katex'),
      code: check('.language-js'),
      mermaid: check('.language-mermaid svg'),
      count: check('.vditor-counter'),
      fullscreen: check('[data-type="fullscreen"]'),
      fit: document.body.scrollWidth <= innerWidth,
    }
    const body = document.querySelector('.vditor-ir pre.vditor-reset')
    body.focus()
    const range = document.createRange()
    range.selectNodeContents(body.querySelector('p') ?? body)
    range.collapse(true)
    getSelection().removeAllRanges()
    getSelection().addRange(range)
    body.dispatchEvent(new CompositionEvent('compositionstart', { bubbles: true }))
    document.querySelectorAll('.card')[1].click()
    await wait(30)
    checks.compositionSwitch = document.querySelector('.card.chosen') === document.querySelector('.card')
    await closeRequested({ event: 'tauri://close-requested', id: 1 })
    checks.compositionClose = !destroyed
    body.dispatchEvent(new CompositionEvent('compositionend', { bubbles: true, data: '薄荷' }))
    await wait(100)
    await closeRequested({ event: 'tauri://close-requested', id: 2 })
    checks.closeAfterComposition = destroyed
    click('批量整理')
    await wait(50)
    click('全选本页')
    await wait(50)
    checks.page = document.querySelectorAll('.card[aria-pressed="true"]').length === 50
    document.querySelector('aside nav:last-of-type button:last-child').click()
    await wait(100)
    checks.empty =
      document.querySelectorAll('.card').length === 1 && !document.querySelector('.card[aria-pressed="true"]')
    click('退出多选')
    await wait(80)
    click('首页')
    await wait(100)
    checks.offlineHome = document.querySelector('.home')?.innerText.includes('最近在写') === true
    document.querySelector('.home .row')?.click()
    await wait(100)
    checks.reopen =
      !document.querySelector('.modal') && document.querySelector('.title')?.value === '离线实验'
    async function until(get) {
      for (let i = 0; i < 100; i++) {
        if (get()) return get()
        await wait(40)
      }
      throw Error('未出现 ' + String(get).slice(0, 80))
    }
    const button = (name, selector = '.modal button,.writer button,.settings button') =>
      [...document.querySelectorAll(selector)].find((b) => b.innerText.trim() === name)
    const tap = async (name, selector) => {
      const b = await until(() => button(name, selector))
      if (b.disabled) throw Error('disabled ' + name)
      b.click()
      await wait(100)
      const confirm = button('确认发送', '.outgoing button')
      if (confirm) {
        reviewed = document.querySelector('.outgoing pre').innerText
        confirm.click()
        await wait(100)
      }
    }
    const close = async () => {
      document.querySelector('.modal .close').click()
      await wait(100)
    }
    try {
      window.dispatchEvent(new KeyboardEvent('keydown', { key: 'f', ctrlKey: true }))
      await wait(80)
      checks.searchKey = document.activeElement?.type === 'search'
      click('设置')
      await tap('入门引导')
      await tap('下一步')
      checks.guide = document.querySelector('.modal').innerText.includes('选择笔记类型')
      await tap('上一步')
      await tap('跳过')
      checks.noProgressWrite = requests.length === 0
      click('设置')
      await tap('本机与同步')
      checks.updateLater = !document.querySelector('.update-notice') && !installAttempts
      await tap('检查更新')
      if (stop('updates')) return
      await tap('下载并重启', '.update-notice button')
      checks.updateFailure = updateChecks === 2 && installAttempts === 1 &&
        document.querySelector('.update-notice')?.innerText.includes('模拟下载中断') &&
        !document.querySelector('.update-progress[open]')
      await tap('稍后', '.update-notice button')
      await tap('逻辑图库')
      await tap('合成图 · 已缓存')
      await until(() => document.querySelector('.modal img')?.naturalWidth)
      checks.offlineGraph = requests.length === 0
      await close()
      await tap('笔记', '.rail button')
      document.querySelector('article .paused').click()
      await until(() => document.querySelector('article .connected'))
      await wait(250)
      checks.noPaidCalls = !requests.some((r) => r.method !== 'GET')
      click('设置')
      await tap('个人资料')
      await until(() => button('保存资料', '.settings button'))
      if (stop('settings')) return
      checks.account = document.querySelector('.settings').innerText.includes('fixture')
      profile.username = '网页改名'
      await tap('保存资料')
      checks.settingsRace =
        document.querySelector('.settings').innerText.includes('变化') &&
        !requests.some((r) => r.method === 'PUT')
      await tap('重新加载账号资料')
      await tap('书写与伴写')
      checks.companion = document.querySelector('.content').innerText.includes('联想')
      await tap('AI 模型')
      await until(() => document.querySelector('.content').innerText.includes('模型'))
      checks.models = !document.querySelector('.modal')
      await tap('插件市场', '.rail button')
      await until(() => document.querySelector('.market')?.innerText.includes('发现插件'))
      checks.market =
        document.querySelector('.market').innerText.includes('调用记录') && !document.querySelector('.modal')
      if (stop('market')) return
      await tap('笔记', '.rail button')
      if (stop('notes')) return
      const root = document.querySelector('.vditor-ir pre.vditor-reset')
      const nodes = document.createTreeWalker(root, NodeFilter.SHOW_TEXT)
      let node
      while ((node = nodes.nextNode()) && !node.textContent.includes('薄荷')) {}
      const selected = document.createRange()
      const pos = node.textContent.indexOf('薄荷')
      selected.setStart(node, pos)
      selected.setEnd(node, pos + 2)
      getSelection().removeAllRanges()
      getSelection().addRange(selected)
      await tap('AI 助手', 'article button')
      await until(() => document.querySelector('.writer .ai'))
      checks.sideBySide =
        !document.querySelector('.overlay') &&
        root.isContentEditable &&
        root.offsetWidth > 200 &&
        root.getBoundingClientRect().right <=
          document.querySelector('.writer').getBoundingClientRect().left + 1
      checks.toolbarIcons =
        document.querySelector('.vditor-toolbar [data-type=bold] use')?.getBoundingClientRect().width > 0
      if (stop('ai')) return
      await tap('润色')
      checks.rewrite = document.querySelector('.review')?.innerText.includes('清新') && !inserted
      await tap('取消', '.review button')
      await tap('问答', '.ai__nav button')
      for (const q of ['第一轮', '第二轮']) {
        const input = await until(() => document.querySelector('.ai__textarea'))
        input.value = q
        input.dispatchEvent(new Event('input', { bubbles: true }))
        await wait(20)
        await tap('发送', '.ai__input button')
      }
      checks.conversation =
        chats.length === 2 &&
        chats[1].sessionId === 1234 &&
        chats[1].noteId === 900 &&
        document.querySelector('.ai__messages').innerText.includes('合成回答')
      await tap('插件', '.ai__nav button')
      await tap('运行')
      const request = requests.find((q) => q.url === '/ai/tools/run')
      checks.pluginSelection =
        request?.data.selection === '薄荷' &&
        request.data.noteId >= 900 &&
        reviewed.includes('薄荷') &&
        !reviewed.includes('graph TD')
      await tap('插入正文')
      checks.onlyPreview = !inserted && document.querySelector('.review')?.innerText.includes('读书摘录')
      await tap('确认写入本机')
      checks.inserted = inserted?.fields.content.includes('读书摘录') === true
      await until(() => !document.querySelector('.writer'))
      await tap('AI 助手', 'article button')
      window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }))
      await wait(100)
      checks.esc = !document.querySelector('.writer')
      notes[0].serverId = null
      await tap('首页', '.rail button')
      document.querySelector('.home .row').click()
      await wait(400)
      const localBody = document.querySelector('.vditor-ir pre.vditor-reset')
      const localRange = document.createRange()
      const localText = document.createTreeWalker(localBody, NodeFilter.SHOW_TEXT).nextNode()
      localRange.setStart(localText, 0)
      localRange.setEnd(localText, 2)
      getSelection().removeAllRanges()
      getSelection().addRange(localRange)
      await tap('AI 助手', 'article button')
      await tap('扩写')
      checks.localRewrite =
        chats.length === 3 &&
        !chats[2].noteId &&
        chats[2].question.includes('薄荷') &&
        !chats[2].question.includes('graph TD') &&
        !!document.querySelector('.review')
      await tap('取消', '.review button')
      await tap('问答', '.ai__nav button')
      const localInput = document.querySelector('.ai__textarea')
      localInput.value = '取消这个问题'
      localInput.dispatchEvent(new Event('input', { bubbles: true }))
      await wait(20)
      button('发送', '.ai__input button').click()
      await wait(50)
      await tap('取消', '.outgoing button')
      checks.cancelBeforeSend = chats.length === 3
      notes[1].fields = { ...fields, title: notes[1].title, content: '灵感全文' }
      notes[2].fields = { ...fields, title: notes[2].title, content: '阅读全文' }
      document.querySelector('.ai__choose').click()
      const search = await until(() => document.querySelector('.scope input[type=search]'))
      for (const term of ['灵感', '阅读']) {
        search.value = term
        search.dispatchEvent(new Event('input', { bubbles: true }))
        await wait(350)
        document.querySelector('.matches input').click()
      }
      await wait(50)
      checks.scopeSelection = document.querySelectorAll('.scope .chip').length === 2
      if (stop('scope')) return
      await tap('插件', '.ai__nav button')
      await tap('运行', '.btn--scene')
      const plugin = requests.filter(r => r.url === '/ai/tools/run').at(-1).data
      checks.scopePlugin = !plugin.noteId && !plugin.selection && plugin.sources.map(n => n.content).join(',') === '灵感全文,阅读全文'
        && reviewed.includes('灵感') && reviewed.includes('阅读') && !reviewed.includes('薄荷')
      await tap('预览联网请求', '.args button')
      const extension = requests.filter(r => r.url === '/ai/tools/run').at(-1).data
      checks.scopeArgs = extension.params.contextField === 'text' && extension.sources.length === 2
      await tap('问答', '.ai__nav button')
      const field = document.querySelector('.ai__textarea')
      field.value = '比较一下'
      field.dispatchEvent(new Event('input', { bubbles: true }))
      await wait(20)
      const batch = () => requests.filter(r => r.url === '/ai/notes')
      const buttons = '.el-overlay:last-of-type .notes-scope-confirm button'
      await tap('发送', '.ai__input button')
      const review = document.querySelector('.notes-scope-confirm').innerText
      await tap('取消', buttons)
      await wait(300)
      checks.scopeCancel = !batch().length && review.includes('灵感') && review.includes('阅读')
      await tap('发送', '.ai__input button')
      await tap('确认发送', buttons)
      await until(() => document.querySelector('.ai__messages')?.innerText.includes('综合回答'))
      checks.scopeChat = batch()[0].data.sources.map(n => n.content).join(',') === '灵感全文,阅读全文'
      await tap('工具', '.ai__nav button')
      await tap('润色')
      await tap('确认发送', buttons)
      await until(() => document.querySelectorAll('.review-row').length === 2)
      checks.scopePreview = batch().length === 3 && notes[1].rev === 1 && notes[2].rev === 1
      await tap('查看差异')
      await tap('跳过此篇', '.el-dialog button')
      await wait(320)
      await tap('查看差异')
      await tap('确认写回此篇', '.el-dialog button')
      await wait(320)
      checks.scopeApply = notes[1].rev === 1 && notes[2].fields.content === '润色后 阅读全文' && inserted.id === 3
      await tap('清空', '.scope button')
      checks.scopeReset = !document.querySelector('.review-row') && !document.querySelector('.scope .chip')
      await tap('关闭', '.writer-bar button')
      await tap('设置', '.rail button')
      await tap('外观偏好')
      if (stop('appearance')) return
      await tap('夜间')
      await tap('保存到账号')
      checks.themeSaved = status.prefs.dark === true
      checks.dark =
        document.documentElement.dataset.theme === 'dark' && document.body.scrollWidth <= innerWidth
      document.querySelector('.sign-out').click()
      await tap('保留副本退出')
      await until(() => document.querySelector('.login'))
      if (stop('login')) return
      checks.logoutClean =
        !document.body.innerText.includes('合成回答') &&
        !document.body.innerText.includes('读书摘录') &&
        !document.querySelector('.editor')
      await tap('注册', '.login .seg button')
      checks.register = !!document.querySelector('#f-username') && !!document.querySelector('#f-email')
      await tap('忘记密码', '.login .seg button')
      checks.reset =
        !document.querySelector('#f-username') &&
        !document.querySelector('#f-confirm') &&
        !document.querySelector('#f-email')
      async function fill(id, value) {
        const field = document.querySelector('#f-' + id)
        field.value = value
        field.dispatchEvent(new Event('input', { bubbles: true }))
        field.dispatchEvent(new Event('blur'))
        await wait(25)
      }
      async function submitAccount() {
        await fill('account', 'fixture81')
        if (document.querySelector('#f-username')) {
          await fill('username', '小禾')
          await fill('email', 'demo@example.invalid')
          await fill('question', '密保问题是什么？')
        } else await tap('下一步', '.login form button')
        await fill('answer', 'fixture-answer')
        await fill('password', 'samplePassword81')
        await fill('confirm', 'samplePassword81')
        document.querySelector('.login form').requestSubmit()
        await wait(160)
      }
      await submitAccount()
      checks.resetSubmit = requests.some(
        (r) => r.op === 'recovery/reset' && r.q.answer === 'fixture-answer' && !r.q.email && r.q.newPassword === 'samplePassword81',
      )
      await tap('注册', '.login .seg button')
      await submitAccount()
      checks.registerSubmit =
        requests.some((r) => r.op === 'check-account' && r.q.account === 'fixture81') &&
        requests.some((r) => r.op === 'register' && r.q.username === '小禾') &&
        requests.some((r) => r.op === 'login' && r.q.username === 'fixture81') &&
        !!document.querySelector('.home')
      checks.signinFit = document.body.scrollWidth <= innerWidth
    } catch (e) {
      failures.push(
        String(e) +
          ' ' +
          (document.querySelector('.modal')?.innerText || document.body.innerText).slice(0, 350),
      )
    }
    document.title = JSON.stringify({ checks, failures })
  })
}
const server = createServer((req, res) => {
  try {
    const url = new URL(req.url, 'http://localhost')
    const path = resolve(root, '.' + (url.pathname === '/' ? '/index.html' : url.pathname))
    if (!path.startsWith(resolve(root) + sep)) throw Error()
    res.setHeader('Content-Security-Policy', config.app.security.csp)
    res.setHeader('Content-Type', (types[extname(path)] || 'application/octet-stream') + '; charset=utf-8')
    if (url.pathname === '/fixture.js') return res.end('(' + fixture.toString() + ')()')
    const data = readFileSync(path)
    res.end(
      url.pathname === '/'
        ? data.toString().replace('<head>', '<head><script src="/fixture.js"></script>')
        : data,
    )
  } catch {
    res.writeHead(404).end()
  }
})
await new Promise((r) => server.listen(0, '127.0.0.1', r))
const dir = mkdtempSync(join(tmpdir(), 'xiaowo-smoke-'))
try {
  const browser = spawn(
    process.env.CHROME || 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe',
    [
      '--headless',
      '--disable-background-networking',
      '--no-first-run',
      '--no-default-browser-check',
      '--user-data-dir=' + dir,
      '--window-size=' + (process.argv[2] || '880,600'),
      '--force-device-scale-factor=' + (process.argv[3] || '1'),
      '--virtual-time-budget=30000',
      ...(process.argv[4] ? ['--screenshot=' + resolve('out/rc2-' + process.argv[4] + '.png')] : []),
      '--dump-dom',
      'http://127.0.0.1:' + server.address().port + '/?shot=' + encodeURIComponent(process.argv[4] || ''),
    ],
    { windowsHide: true, timeout: 45000, stdio: ['ignore', 'pipe', 'ignore'] },
  )
  let html = ''
  browser.stdout.setEncoding('utf8').on('data', (chunk) => (html += chunk))
  await new Promise((resolve, reject) => {
    browser.on('error', reject)
    browser.on('close', resolve)
  })
  const data = html.match(/<title>(.*?)<\/title>/)?.[1]
  console.log(data)
  const { checks, failures } = JSON.parse(data)
  assert.deepEqual(failures, [])
  assert.ok(Object.values(checks).every(Boolean))
} finally {
  server.close()
  rmSync(dir, { recursive: true, force: true, maxRetries: 5 })
}
