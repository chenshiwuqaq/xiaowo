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
    title: '同名' + i,
    fields: { ...fields },
    cloud: 1,
    sync: { kind: 'downloaded', copies: null },
  }))
  const status = {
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
    username: '测试者',
    account: 'fixture',
    email: 'a@example.invalid',
    guideStep: 0,
    noteTypes: { items: [{ id: 1, name: '测试类型', plugins: ['user:12'], allExtensions: false }] },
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
  window.__TAURI_INTERNALS__ = {
    metadata: { currentWindow: { label: 'main' } },
    transformCallback: (callback) => {
      closeRequested = callback
      return 1
    },
    async invoke(cmd, { op, q, channel, sessionId, question, noteId }) {
      if (cmd === 'chat') {
        chats.push({ sessionId, question, noteId })
        channel.onmessage({ delta: '合成回答', sessionId: 1234 })
        return
      }
      if (cmd === 'plugin:window|destroy') destroyed = true
      if (cmd !== 'workspace') return 1
      q = JSON.parse(JSON.stringify(q ?? {}))
      if (op === 'resume') return { account: 3, session: 'fixture' }
      if (op === 'deskCache') return q.data ? (cache[q.name] = q.data) : cache[q.name]
      if (op === 'logout') return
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
        if (q.url === '/user/profile') return structuredClone(profile)
        if (q.url === '/ai/status') return { configured: true, model: 'fixture' }
        if (q.url === '/ai/tools')
          return [
            { id: 'user:12', origin: 'user', name: '整理读书摘录', renderType: 'text', insertable: true },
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
      if (op === 'list') return structuredClone(notes.slice(q.offset, q.offset + 51))
      if (op === 'home') return { recent: notes.slice(0, 3), pinned: [], estimate: 8, stats: null }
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
    const check = (selector) => !!document.querySelector('.editor ' + selector)
    const click = (label) =>
      [...document.querySelectorAll('aside button')].find((b) => b.innerText.trim() === label).click()
    for (let i = 0; i < 100 && !check('.language-mermaid svg'); i++) await wait(60)
    const checks = {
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
    click('首页')
    await wait(100)
    checks.offlineHome = document.querySelector('.modal')?.innerText.includes('最近在写') === true
    document.querySelector('.modal .sides button')?.click()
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
    const button = (name, selector = '.modal button') =>
      [...document.querySelectorAll(selector)].find((b) => b.innerText.trim() === name)
    const tap = async (name, selector) => {
      const b = await until(() => button(name, selector))
      b.click()
      await wait(100)
    }
    const close = async () => {
      document.querySelector('.modal .close').click()
      await wait(100)
    }
    try {
      window.dispatchEvent(new KeyboardEvent('keydown', { key: 'f', ctrlKey: true }))
      checks.searchKey = document.activeElement?.type === 'search'
      click('设置')
      await tap('回看入门引导')
      await tap('下一步')
      checks.guide = document.querySelector('.modal').innerText.includes('选择笔记类型')
      await tap('上一步')
      await tap('跳过')
      checks.noProgressWrite = requests.length === 0
      click('设置')
      await tap('逻辑图库')
      await tap('合成图 · 已缓存')
      await until(() => document.querySelector('.modal img')?.naturalWidth)
      checks.offlineGraph = requests.length === 0
      await close()
      document.querySelector('article .paused').click()
      await until(() => document.querySelector('article .connected'))
      await wait(250)
      checks.noPaidCalls = !requests.some((r) => r.method !== 'GET')
      click('设置')
      await tap('账号资料与同步偏好')
      await until(() => document.querySelector('.modal legend'))
      checks.account = document.querySelector('.modal legend').innerText === 'fixture'
      profile.username = '网页改名'
      await tap('同步偏好')
      checks.settingsRace =
        document.querySelector('.modal').innerText.includes('变化') &&
        !requests.some((r) => r.method === 'PUT')
      await close()
      click('插件')
      await until(() => document.querySelector('.shared')?.innerText.includes('发现插件'))
      checks.market = document.querySelector('.shared').innerText.includes('调用记录')
      await close()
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
      await tap('在线工具', 'article button')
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
      await until(() => !document.querySelector('.modal'))
      click('设置')
      await wait(80)
      document.querySelector('.modal input[type="checkbox"]').click()
      await wait(120)
      checks.dark =
        document.documentElement.dataset.theme === 'dark' && document.body.scrollWidth <= innerWidth
      window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }))
      await wait(100)
      checks.esc = !document.querySelector('.modal')
      click('退出')
      await tap('保留副本退出')
      await until(() => document.querySelector('.signin'))
      checks.logoutClean =
        !document.body.innerText.includes('合成回答') &&
        !document.body.innerText.includes('读书摘录') &&
        !document.querySelector('.editor')
      await tap('注册', '.signin button')
      checks.register = !!document.querySelector('.signin input[type=email]')
      await tap('找回密码', '.signin button')
      checks.reset = !!button('重置密码', '.signin button')
      checks.signinFit = document.body.scrollWidth <= innerWidth
    } catch (e) {
      failures.push(String(e) + ' ' + (document.querySelector('.modal')?.innerText || '').slice(0, 150))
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
      '--dump-dom',
      'http://127.0.0.1:' + server.address().port,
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
