// Executed only by the opt-in WebView2 test against an isolated local server.
window.addEventListener('load', async () => {
  const delay = (ms) => new Promise((resolve) => setTimeout(resolve, ms))
  const one = (selector) => document.querySelector(selector)
  const all = (selector) => Array.from(document.querySelectorAll(selector))
  const has = (selector, text) => one(selector)?.textContent.includes(text)
  let stage = 'boot'
  const mark = (name) => {
    stage = name
    document.title = 'check:' + name
  }
  const wait = async (fn, ms = 9500) => {
    const end = Date.now() + ms
    while (Date.now() < end) {
      const value = fn()
      if (value) return value
      await delay(75)
    }
    throw Error('timeout')
  }
  const btn = (name, selector = 'button') =>
    all(selector).find((el) => !el.disabled && el.innerText.trim() === name)
  async function click(name, selector) {
    const button = await wait(() => btn(name, selector))
    button.click()
    await delay(180)
  }
  async function fill(selector, value) {
    const field = await wait(() => one(selector))
    field.focus()
    field.value = value
    field.dispatchEvent(new Event('input', { bubbles: true }))
    field.blur()
    await delay(45)
  }
  const nav = (name) => click(name, '.rail button')
  const tab = (name) => click(name, '.options button')
  const name = 'win' + crypto.randomUUID().replaceAll('-', '').slice(0, 12)
  const password = () => crypto.randomUUID().slice(0, 18)
  const old = password(),
    fresh = password(),
    email = name + '@example.invalid'
  const auth = async (p, mail) => {
    await fill('#f-account', name)
    if (one('#f-username')) await fill('#f-username', '小禾')
    await fill('#f-password', p)
    if (one('#f-confirm')) await fill('#f-confirm', p)
    if (one('#f-email')) await fill('#f-email', mail)
    one('.login form').requestSubmit()
    await delay(240)
  }
  async function logout() {
    one('.sign-out').click()
    await click('保留副本退出')
    await wait(() => one('.login form'))
  }
  // Accept only the two expected consent prompts for this disposable local model.
  window.confirm = (msg) => /启用后|确认发出在线请求/.test(msg)
  try {
    mark('register')
    await click('注册', '.seg button')
    await auth(old, email)
    await wait(() => one('.home'))
    mark('registered')
    await delay(900)
    if (one('.modal')) await click('跳过', '.modal button')
    await logout()
    mark('wrong-email')
    await click('忘记密码', '.seg button')
    await auth(fresh, 'unused@example.invalid')
    await wait(() => one('.strip--bad'))
    mark('reset')
    await auth(fresh, email)
    await wait(() => one('.strip--good'))
    mark('old-password-rejected')
    await auth(old)
    await wait(() => one('.strip--bad'))
    mark('new-login')
    await auth(fresh)
    await wait(() => one('.home'))
    await delay(1500)
    if (one('.modal')) await click('跳过', '.modal button')
    mark('profile')
    await nav('设置')
    await fill('.settings textarea', '窗边的薄荷')
    await click('保存资料', '.settings button')
    await wait(() => has('.fb', '已保存'))
    await click('重新加载账号资料')
    await wait(() => one('.settings textarea')?.value === '窗边的薄荷')
    mark('appearance')
    await tab('外观偏好')
    await click('夜间', '.settings button')
    await click('保存到账号', '.settings button')
    await wait(() => has('.fb', '已保存') && document.documentElement.dataset.theme === 'dark')
    mark('model-form')
    await tab('AI 模型')
    await wait(() => one('.settings .empty'))
    await delay(500)
    await click('新增配置', '.settings button')
    await fill('.model-form input[type=text]', 'http://127.0.0.1:__MODEL_PORT__/v1')
    await fill('.model-form .app-select__input', 'qwen:4b')
    await fill('.model-form input[type=password]', 'isolated-local-model')
    if (!one('.model-form').checkValidity()) throw Error('invalid-form')
    mark('model-check')
    await click('检查连接', '.model-form button')
    await wait(() => has('.test-result__head', '连通成功') && one('.test-result__sample'), 35000)
    mark('model-save')
    await click('保存', '.model-form button')
    await wait(() => has('.cfg-list', 'qwen:4b'))
    if (has('.cfg-list', 'isolated-local-model')) throw Error('key exposed')
    if (btn('设为默认', '.cfg-list button')) await click('设为默认', '.cfg-list button')
    await wait(() => has('.cfg__name', '默认'))
    mark('model-edit')
    await click('编辑', '.cfg-list button')
    await fill('.model-form .app-select__input', 'missing-model:invalid')
    await click('检查连接', '.model-form button')
    await wait(() => one('.test-result--err'))
    await fill('.model-form .app-select__input', 'qwen:4b')
    await click('检查连接', '.model-form button')
    await wait(() => one('.test-result--ok .test-result__sample'), 35000)
    await click('取消', '.model-form button')
    mark('assign')
    one('.models .app-select__trigger').click()
    const option = await wait(() =>
      all('.app-select__option').find((el) => el.textContent.includes('qwen:4b')),
    )
    option.click()
    await wait(() => has('.models .app-select__trigger', 'qwen:4b'))
    mark('writing')
    await tab('书写与伴写')
    const automatic = await wait(() => one('[data-guide=companion] input'))
    if (automatic.checked) throw Error('unexpected opt-in')
    automatic.click()
    await click('保存设置', '.settings button')
    await wait(() => has('.fb', '已保存'))
    await tab('AI 模型')
    await wait(() => has('.models .app-select__trigger', 'qwen:4b'))
    mark('local-draft')
    await nav('笔记')
    await click('新建笔记', 'aside button')
    await fill('.title', '春天的早晨')
    const local = await wait(() => one('.editor .vditor-ir pre[contenteditable=true]'))
    local.focus()
    getSelection().selectAllChildren(local)
    getSelection().collapseToEnd()
    document.execCommand('insertText', false, '第一缕阳光照进房间，')
    mark('local-ghost')
    const discarded = await wait(() => one('.ghost')?.innerText.trim(), 16000)
    local.dispatchEvent(
      new KeyboardEvent('keydown', { key: 'Escape', code: 'Escape', bubbles: true, cancelable: true }),
    )
    await wait(() => !one('.ghost'))
    if (local.innerText.includes(discarded)) throw Error('discarded suggestion present')
    mark('sync-enable')
    await nav('设置')
    await tab('本机与同步')
    await click('立即同步', '.device button')
    await delay(1500)
    mark('permissions')
    await click('核对旧稿并开启上传')
    mark('inventory')
    await click('已核对，允许自动上传')
    mark('upload')
    await wait(() => btn('关闭本账号自动上传'))
    await delay(900)
    mark('create')
    await nav('笔记')
    await wait(() => one('.editor .vditor-ir pre[contenteditable=true]'))
    await wait(() => has('article header', '已同步'), 18000)
    mark('conversation')
    await click('AI 助手', 'article button')
    await click('问答', '.writer button')
    for (const [i, q] of ['请只回答数字 5', '上一个数字加一，直接回答数字'].entries()) {
      await fill('.ai__textarea', q)
      await click('发送', '.ai__input button')
      await click('确认发送', '.outgoing button')
      await wait(
        () => all('.ai__messages button').filter((b) => b.innerText.trim() === '插入正文').length === i + 1,
        35000,
      )
    }
    await click('关闭', '.writer-bar button')
    mark('companion')
    await delay(500)
    if (document.hidden) throw Error('hidden')
    if (!matchMedia('(pointer: fine)').matches) throw Error('pointer')
    const surface = one('.editor .vditor-ir pre[contenteditable=true]')
    surface.focus()
    getSelection().selectAllChildren(surface)
    getSelection().collapseToEnd()
    document.execCommand('insertText', false, '春天来了，窗台上的薄荷长出了新叶，')
    mark('ghost')
    const ghost = await wait(() => one('.ghost')?.innerText.trim(), 17000)
    if (surface.innerText.includes(ghost)) throw Error('inserted early')
    mark('accept')
    surface.dispatchEvent(
      new KeyboardEvent('keydown', { key: 'Tab', code: 'Tab', bubbles: true, cancelable: true }),
    )
    await wait(() => surface.innerText.includes(ghost) && !one('.ghost'))
    await wait(() => has('article header', '已同步'), 18000)
    mark('reload')
    await delay(800)
    await logout()
    await auth(fresh)
    await wait(() => one('.home .row'))
    await nav('笔记')
    await wait(() => has('.vditor-ir pre.vditor-reset', ghost))
    await wait(() => document.documentElement.dataset.theme === 'dark')
    mark('rewrite')
    const body = one('.vditor-ir pre.vditor-reset')
    const nodes = document.createTreeWalker(body, NodeFilter.SHOW_TEXT)
    let node
    while ((node = nodes.nextNode()) && !node.textContent.includes('阳光')) {}
    if (!node) throw Error('missing saved text')
    const range = document.createRange()
    range.setStart(node, 0)
    range.setEnd(node, node.textContent.indexOf('阳光') + 2)
    getSelection().removeAllRanges()
    getSelection().addRange(range)
    const original = body.innerText
    await click('AI 助手', 'article button')
    await click('润色', '.writer button')
    await click('确认发送', '.outgoing button')
    await wait(() => btn('确认写入本机', '.review button'), 35000)
    await click('取消', '.review button')
    if (body.innerText !== original) throw Error('changed after cancel')
    mark('done')
  } catch (e) {
    const error = one(
      '.strip--bad,.settings .fb--err,.test-result__msg,.toast.failure,.note--bad,.el-message--error',
    )
    const safe = error?.textContent?.slice(0, 100).replace(/[a-zA-Z0-9_-]{10,}/g, '…') || ''
    document.title = 'check:failed ' + stage + ' ' + String(e.message).slice(0, 80) + ' ' + safe
  }
})
