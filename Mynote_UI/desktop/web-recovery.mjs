// Run via test_windows_app.py --web-only. Real web build and HTTPS API, no simulated responses.
import { readFileSync } from 'node:fs'
import { resolve, sep, extname } from 'node:path'
import { createServer } from 'node:http'
import { request } from 'node:https'
import { spawn } from 'node:child_process'
import { once } from 'node:events'
import { X509Certificate } from 'node:crypto'

async function check() {
  const one = (selector) => document.querySelector(selector)
  const delay = (ms) => new Promise((done) => setTimeout(done, ms))
  const until = async (fn) => {
    for (let i = 0; i < 150; i++) {
      if (fn()) return fn()
      await delay(65)
    }
    throw Error('timeout')
  }
  async function fill(selector, value) {
    const item = await until(() => one(selector))
    item.value = value
    item.dispatchEvent(new Event('input', { bubbles: true }))
  }
  async function click(label) {
    const b = await until(() =>
      [...document.querySelectorAll('button')].find((el) => !el.disabled && el.innerText.trim() === label),
    )
    b.click()
    await delay(100)
  }
  const secret = () => crypto.randomUUID().slice(0, 16)
  const account = 'web' + secret().replaceAll('-', '')
  const old = secret(),
    fresh = secret(),
    original = secret(),
    changed = secret()
  let stage = 'register'
  async function submit(pwd, answer) {
    if (one('#f-account').value !== account) await fill('#f-account', account)
    await fill('#f-password', pwd)
    if (one('#f-confirm')) await fill('#f-confirm', pwd)
    if (answer) await fill('#f-answer', answer)
    one('.login form').requestSubmit()
    await delay(150)
  }
  try {
    await click('注册')
    await fill('#f-username', '小禾')
    await fill('#f-email', account + '@example.invalid')
    await fill('#f-question', '我的第一组暗号？')
    await submit(old, original)
    await until(() => one('.me'))
    stage = 'settings'
    await delay(600)
    if (one('.skip')) {
      one('.skip').click()
      await click('确认跳过')
    }
    one('.me').click()
    const security = await until(() =>
      [...document.querySelectorAll('.settings__nav button')].find((b) => b.textContent.includes('安全')),
    )
    security.click()
    await until(() => one('#recovery-question')?.value === '我的第一组暗号？')
    await fill('#recovery-question', '我的第二组暗号？')
    await fill('#recovery-answer', changed)
    await fill('#recovery-password', old)
    await click('保存密保')
    await until(() => one('.recovery [role=status]')?.textContent.includes('已保存'))
    await click('出门')
    stage = 'question'
    await click('忘记密码')
    await fill('#f-account', account)
    await click('下一步')
    await until(() => one('label[for=f-answer]')?.textContent.includes('第二组'))
    stage = 'reject'
    await submit(fresh, original)
    await until(() => one('.strip--bad'))
    stage = 'reset'
    await submit(fresh, changed)
    await until(() => one('.strip--good'))
    stage = 'password'
    await submit(old)
    await until(() => one('.strip--bad'))
    await submit(fresh)
    await until(() => one('.me'))
    stage = 'ok'
  } finally {
    await fetch('/result/' + stage, { method: 'POST' })
  }
}

const [port, cert, profile] = process.argv.slice(2)
const ca = new X509Certificate(readFileSync(cert)).toString()
const dist = resolve('Mynote_UI/dist')
const types = {
  '.js': 'application/javascript',
  '.css': 'text/css',
  '.html': 'text/html',
  '.woff2': 'font/woff2',
}
let complete
const outcome = new Promise((resolve) => (complete = resolve))
const server = createServer((req, res) => {
  if (req.url.startsWith('/result/')) {
    res.end()
    complete(req.url.slice(8))
    return
  }
  if (req.url.startsWith('/api/')) {
    const upstream = request(
      {
        hostname: '127.0.0.1',
        port,
        ca,
        path: req.url,
        method: req.method,
        headers: { ...req.headers, host: '127.0.0.1:' + port },
      },
      (response) => {
        res.writeHead(response.statusCode, response.headers)
        response.pipe(res)
      },
    )
    upstream.on('error', () => {
      res.writeHead(502)
      res.end()
    })
    req.pipe(upstream)
    return
  }
  const path = resolve(dist, '.' + (req.url === '/login' ? '/index.html' : req.url.split('?')[0]))
  if (!path.startsWith(dist + sep)) return res.end()
  try {
    const data = readFileSync(path)
    res.setHeader('Content-Type', types[extname(path)] || 'application/octet-stream')
    res.end(
      req.url === '/login'
        ? data
            .toString()
            .replace(
              '</body>',
              '<script>window.addEventListener("load",' + check.toString() + ')</script></body>',
            )
        : data,
    )
  } catch {
    res.writeHead(404)
    res.end()
  }
})
server.listen(0, '127.0.0.1')
await once(server, 'listening')
const chrome = spawn(
  process.env.CHROME || 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe',
  [
    '--headless',
    '--no-first-run',
    '--disable-background-networking',
    '--disable-sync',
    '--user-data-dir=' + profile,
    'http://127.0.0.1:' + server.address().port + '/login',
  ],
  { windowsHide: true, stdio: 'ignore' },
)
try {
  const result = await Promise.race([
    outcome,
    new Promise((done) => setTimeout(() => done('timeout'), 60000).unref()),
  ])
  if (result !== 'ok') throw Error('Web acceptance failed at ' + result)
  console.log('Chrome register, change recovery, reject previous answer, reset and re-login OK')
} finally {
  chrome.kill()
  server.close()
  server.closeAllConnections()
}
