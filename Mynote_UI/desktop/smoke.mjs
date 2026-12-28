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
    rev: 1,
    title: '同名' + i,
    fields: { ...fields },
    cloud: 1,
    sync: { kind: 'edit', copies: null },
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
  let closeRequested
  let destroyed = false
  window.__TAURI_INTERNALS__ = {
    metadata: { currentWindow: { label: 'main' } },
    transformCallback: (callback) => {
      closeRequested = callback
      return 1
    },
    async invoke(cmd, { op, q }) {
      if (cmd === 'plugin:window|destroy') destroyed = true
      if (cmd !== 'workspace') return 1
      if (op === 'resume') return { account: 3, session: 'fixture' }
      if (op === 'status') return status
      if (op === 'list') return notes.slice(q.offset, q.offset + 51)
      if (op === 'home') return { recent: notes.slice(0, 3), pinned: [], estimate: 8, stats: null }
      if (op === 'get') return structuredClone(notes[q.id - 1])
      if (op === 'save') return structuredClone({ ...notes[q.id - 1], fields: q.fields })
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
      '--window-size=880,600',
      '--virtual-time-budget=10000',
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
