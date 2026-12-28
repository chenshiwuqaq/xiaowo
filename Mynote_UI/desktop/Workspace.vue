<script setup lang="ts">
import {
  Collection,
  Plus,
  Search,
  Delete,
  Refresh,
  Setting,
  Upload,
  Download,
  Notebook,
  ArrowLeft,
  ArrowRight,
  Connection,
  EditPen,
  Warning,
} from '@element-plus/icons-vue'
import {computed} from 'vue'
import Online from './Online.vue'
import {openRegistration} from './repository'
import SignIn from './SignIn.vue'
import type {Folder} from './repository'
import Editor from './Editor.vue'
import { useWorkspace } from './useWorkspace'
const {
  closePanel,
  cloud, syncing, networkError, history, verify, onlineAction,
  archives,
  draftChanged,
  readBackup,
  repo,
  status,
  note,
  editor,
  key,
  list,
  offset,
  more,
  term,
  scope,
  folder,
  tag,
  busy,
  loaded,
  error,
  notice,
  panel,
  imports,
  destination,
  category,
  remote,
  conflicts,
  choices,
  preview,
  backups,
  tags,
  locked,
  state,
  edit,
  flush,
  report,
  login,
  logout,
  sync,
  toggle,
  open,
  create,
  trash,
  pick,
  importDocs,
  exportDocs,
  simulate,
  submitRemote,
  review,
  choose,
  resolve,
  preference,
  utility,
  restoreCopy,
  page,
} = useWorkspace()
function flatten(nodes: Folder[], prefix=''): {id:string;name:string}[] {
 return nodes.flatMap(f=>[{id:String(f.id),name:prefix+f.name},...flatten(f.children??[],prefix+f.name+' / ')])
}
const folders = computed(()=>[{id:'0',name:'未分类'},...(!cloud.value?[{id:'1',name:'研究手记'},{id:'2',name:'生活片段'}]:flatten(status.value?.catalog?.folders??[]))])
const types = computed(()=>status.value?.catalog?.types?.items??['科研','生活','小说','随笔'].map((name,i)=>({id:i+1,name})))
const accounts = ['', '小禾', '小满']
const date = (v: number) =>
  new Date(v).toLocaleString('zh-CN', {
    month: 'numeric',
    day: 'numeric',
    hour: '2-digit',
    minute: '2-digit',
  })
</script>
<template>
  <div class="toast" v-if="error || notice" :class="{ failure: error }">
    {{ error || notice }}
    <button v-if="error && note" @click="exportDocs('draft')">另存草稿</button>
    <button v-if="error && note" @click="flush().catch(report)">重试保存</button>
    <button @click="notice = error = ''">关闭</button>
  </div>
  <section v-if="!repo || !status" class="welcome">
    <div class="window" aria-hidden="true">
      <div class="sun"></div>
      <div class="hill"></div>
      <div class="hill front"></div>
    </div>
    <div class="intro">
      <span class="eyebrow">小窝笔记　/　WINDOWS 内测</span>
      <h1>给想法留个小窝</h1>
      <p>登录后可离线写作，笔记加密保存在此电脑。<br />兼容模式支持下载和另存副本，编辑保留在本机。</p>
      <template v-if="loaded">
        <SignIn :busy="busy" @submit="login(3,$event)" />
        <button class="signup" @click="openRegistration().catch(report)">在网页注册账号 ↗</button>
        <details class="demo"><summary>离线体验 · 与正式账号分开保存</summary>
          <button :disabled="busy" @click="login(1)">以小禾体验</button>
          <button :disabled="busy" @click="login(2)">以小满体验</button>
        </details>
      </template>
      <p v-else>正在打开本机工作区…</p>
    </div>
  </section>
  <main
    v-else
    :style="{ '--size': (status.prefs.size || 17) + 'px', '--face': status.prefs.font || 'Microsoft YaHei' }"
  >
    <aside>
      <header>
        <span class="brand"><Notebook />小窝笔记</span
        ><button title="本机与同步" @click="panel = 'settings'"><Setting /></button>
      </header>
      <button class="primary wide" @click="create"><Plus />新建笔记</button>
      <label class="search"
        ><Search /><input v-model="term" placeholder="搜索本机笔记" type="search"
      /></label>
      <nav>
        <button :class="{ active: scope === 'all' }" @click="scope = 'all'"><Collection />全部</button>
        <button :class="{ active: scope === 'pending' }" @click="scope = 'pending'">
          待同步 {{ status.pending }}
        </button>
        <button :class="{ active: scope === 'trash' }" @click="scope = 'trash'" title="回收站">
          <Delete />
        </button>
      </nav>
      <div class="filters">
        <select v-model="folder">
          <option value="">所有目录</option>
          <option v-for="f in folders" :key="f.id" :value="f.id">{{ f.name }}</option>
        </select>
        <input v-model="tag" placeholder="# 筛选标签" />
      </div>
      <button
        v-if="status.conflicts"
        class="warn wide"
        @click="
          scope = 'conflict';
          term = folder = tag = ''
        "
      >
        <Warning />有 {{ status.conflicts }} 篇需要处理
      </button>
      <div class="list">
        <button
          v-for="item in list"
          :key="item.id"
          class="card"
          :class="{ chosen: note?.id === item.id }"
          @click="open(item.id)"
        >
          <strong>{{ item.title || '未命名笔记' }}</strong>
          <span>{{ item.summary || '还没有正文' }}</span>
          <small
            >{{ date(item.modified) }} <b v-if="item.top">置顶</b>
            {{ item.conflict ? '需处理' : item.pending ? '待同步' : '' }}</small
          >
        </button>
        <p v-if="!list.length" class="muted">这里暂时没有笔记</p>
      </div>
      <nav v-if="offset || more">
        <button :disabled="!offset" @click="page(-1)"><ArrowLeft /></button>第 {{ offset / 50 + 1 }} 页<button
          :disabled="!more"
          @click="page(1)"
        >
          <ArrowRight />
        </button>
      </nav>
      <footer>
        <button @click="panel = 'settings'">{{cloud?status.name+' · HTTPS':accounts[repo.account]+' · 本机模拟'}}</button
        ><button
          @click="
            flush()
              .then(() => (panel = 'logout'))
              .catch(report)
          "
        >
          退出
        </button>
      </footer>
    </aside>
    <article>
      <header>
        <button :class="status.online ? 'connected' : 'paused'" @click="toggle">
          <Connection />{{ cloud ? !status.online?'已暂停':status.expired?'待验证':networkError?'连接中断':'云端连接' : status.online ? '模拟在线' : '模拟离线' }}
        </button>
        <button @click="sync(true)" :disabled="!status.online||syncing" title="立即核对全部笔记"><Refresh />{{ state }}</button>
        <div class="spacer"></div>
        <button v-if="cloud" :disabled="syncing||!status.online||status.expired" @click="panel='tools'">在线工具</button>
        <button @click="pick"><Upload />导入</button
        ><button @click="panel = 'export'"><Download />导出</button>
      </header>
      <div v-if="cloud" class="cloudbar">
        <template v-if="status.expired">登录已过期，本机可继续写作 <button @click="panel='reauth'">重新验证</button></template>
        <template v-else-if="networkError">{{ networkError }} <button @click="sync(true)">重试</button></template>
        <template v-else-if="syncing">正在核对笔记 · 已下载 {{status.downloaded}} / {{status.total}} 篇</template>
        <template v-else-if="!status.writable">{{status.canPush?'自动上传已关闭 · 可在设置中开启':'兼容模式 · 修改只保存在本机，不会覆盖网页原文'}}
          <button v-if="status.protocol===0&&note&&!note.remote&&!note.fields.deleted" :disabled="!status.online" @click="panel='copy'">另存云端副本</button>
        </template>
        <template v-else>已下载 {{status.downloaded}} 篇 · 双向同步已开放</template>
      </div>
      <template v-if="note">
        <section class="heading">
          <input
            class="title"
            v-model="note.fields.title"
            :disabled="locked"
            maxlength="200"
            @input="edit"
            placeholder="未命名笔记"
          />
          <div class="meta">
            <select v-model="note.fields.folderId" :disabled="locked" @change="edit">
              <option v-for="f in folders" :key="f.id" :value="f.id">{{ f.name }}</option>
            </select>
            <select v-model="note.fields.noteType" :disabled="locked" @change="edit">
              <option v-for="t in types" :value="t.id" :key="t.id">{{ t.name }}</option>
            </select>
            <input v-model="tags" :disabled="locked" placeholder="标签，逗号分隔" @input="edit" />
            <div class="spacer"></div>
            <button
              :disabled="locked"
              :class="{ active: note.fields.top }"
              @click="
                note.fields.top = !note.fields.top;
                edit()
              "
            >
              {{ note.fields.top ? '取消置顶' : '置顶' }}
            </button>
            <button :disabled="!!note.remote" @click="trash">
              {{ note.fields.deleted ? '还原' : '移入回收站' }}
            </button>
          </div>
          <button class="warn wide" v-if="note.remote" @click="review">
            本机和{{cloud?'网页':'模拟网页'}}有不同修改，点击对照处理
          </button>
        </section>
        <Editor
          :key="key"
          ref="editor"
          :locked="locked"
          :repo="repo"
          :content="note.fields.content"
          :dark="!!status.prefs.dark"
          @edited="edit"
          @error="report"
        />
        <footer>
          <span>本机版本 {{ note.rev }}　·　{{cloud ? status.protocol===0 ? (note.serverId?'已关联云端':'仅本机'):'云端版本 '+note.cloud:'模拟端版本 '+note.cloud}}</span>
          <button v-if="cloud" :disabled="!note.serverId||!status.online||syncing||status.expired" @click="onlineAction('history')">云端历史</button>
          <button v-else :disabled="!note.serverId" @click="simulate"><EditPen />模拟网页修改</button>
          <button @click="flush().catch(report)">保存　Ctrl + S</button>
        </footer>
      </template>
      <div v-else class="empty">
        <Notebook />
        <h2>选一篇笔记，继续写</h2>
        <button class="primary" @click="create">新建笔记</button>
      </div>
    </article>
    <div v-if="panel" class="overlay" @click.self="closePanel">
      <section class="modal" role="dialog">
        <button class="close" @click="closePanel">关闭</button>
        <Online v-if="panel==='tools'" :repo="repo" />
        <template v-if="panel === 'settings'">
          <h2>本机与同步</h2>
          <template v-if="cloud">
            <p>{{status.name}} · HTTPS · 47.121.202.205<br />{{status.writable?'已启用双向同步。':status.canPush?'当前只下载云端笔记。':'服务端暂未开放版本写入。本机待同步稿请保留或导出，另存副本不会清除队列。'}}</p>
            <label v-if="status.canPush"><input type="checkbox" :disabled="syncing||busy" v-model="status.prefs.upload" @change="preference" /> 允许自动上传本账号的所有待同步更改（含旧稿和移入回收站的操作）</label>
            <p v-if="status.catalog?.missing">云端清单中有 {{ status.catalog.missing }} 篇旧笔记已找不到。本机保留了这些笔记，请在网页核对。</p>
            <button :disabled="!status.online||status.checkedIn||syncing||status.expired" @click="onlineAction('checkin')">{{status.checkedIn?'今日已签到':'在线签到'}}</button>
            <button @click="panel='reauth'">重新验证</button>
          </template>
          <p v-else>正在使用内置模拟端，草稿与云端账号隔离。</p>
          <p>
            已下载 {{ status.downloaded }} / {{ status.total }} 篇　·　{{ status.pending }} 篇待同步　·　{{
              status.conflicts
            }}
            篇冲突
          </p>
          <p>
            最近同步 {{ status.last ? date(status.last) : '尚未同步' }}　·　{{cloud?'账号成长':'模拟写作'}} {{ status.xp }} XP　·　{{
              status.events
            }}
            条待核算
          </p>
          <button
            @click="
              panel = '';
              sync(true)
            "
            :disabled="!status.online"
          >
            立即同步</button
          ><button @click="toggle">{{ status.online ? '暂停同步' : '恢复连接' }}</button>
          <hr />
          <label><input type="checkbox" v-model="status.prefs.dark" @change="preference" /> 深色模式</label>
          <select v-model="status.prefs.font" @change="preference">
            <option :value="undefined">默认字体</option>
            <option>SimSun</option>
            <option>Ma Shan Zheng</option>
            <option>ZCOOL XiaoWei</option>
          </select>
          <label
            >字号
            <input type="range" min="14" max="26" v-model.number="status.prefs.size" @change="preference" />
            {{ status.prefs.size || 17 }}</label
          >
          <hr />
          <label v-if="!cloud||status.protocol===1"
            ><input type="checkbox" v-model="status.prefs.download" @change="preference" />
            下载已授权图片供离线使用</label
          >
          <p>本机图片 {{ (status.bytes / 1048576).toFixed(2) }} MB。仅清理可重新下载的缓存。</p>
          <button @click="utility('cache')">清理缓存</button
          ><button @click="utility('backup')">加密备份</button>
          <button @click="utility('backups')">查看备份</button>
          <button @click="utility('diagnostics')">导出脱敏诊断</button>
          <button @click="utility('reindex')">重建索引</button
          ><button @click="utility('recoveries')">合并前的原稿</button>
        </template>
        <template v-if="panel==='reauth'"><h2>验证当前账号</h2>
          <p>请使用原账号登录以恢复同步。切换账号请先退出。</p>
          <SignIn verify :busy="busy" @submit="verify" />
        </template>
        <template v-if="panel==='copy'">
          <h2>另存云端副本</h2>
          <p>以「副本 · {{note?.fields.title}}」新建一篇云端笔记，发送标题、正文、目录、标签和类型。原文不变，本机待同步稿仍将保留。旧服务会按今天的新建记录统计字数。含本机图片的文稿请先导出 ZIP。</p>
          <button @click="closePanel">取消</button>
          <button class="primary" :disabled="busy||syncing" @click="onlineAction('copy')">确认创建副本</button>
        </template>
        <template v-if="panel==='history'">
          <h2>云端历史</h2>
          <p v-if="!history.length">暂无历史快照</p>
          <p v-for="(h,i) in history" :key="i">{{h.createTime}} · {{h.title}} · {{h.wordCount}} 字 · {{h.source}}</p>
        </template>
        <template v-if="panel === 'export'">
          <h2>导出笔记</h2>
          <p>导出的是明文副本，请妥善保管。ZIP 会包含已保存的图片，缺失资源列在清单中。</p>
          <template v-if="note"
            ><button @click="exportDocs('md')">Markdown</button><button @click="exportDocs('txt')">TXT</button
            ><button @click="exportDocs('images')">本篇含图片 ZIP</button></template
          >
          <button @click="exportDocs('all')">全部正常笔记 ZIP</button
          ><button v-if="status.pending" @click="exportDocs('pending')">待同步 ZIP</button>
        </template>
        <template v-if="panel === 'import'">
          <h2>导入文档</h2>
          <p>每个文档新建一篇同名笔记，保留已有笔记。图片路径只保留原文。</p>
          <select v-model="destination">
            <option v-for="f in folders" :key="f.id" :value="f.id">{{ f.name }}</option>
          </select>
          <select v-model="category">
            <option v-for="t in types" :key="t.id" :value="t.id">{{ t.name }}</option>
          </select>
          <p v-for="(file, i) in imports" :key="i">
            {{ file.name }}　{{ file.done ? '已导入' : file.error || '待导入' }}
          </p>
          <button class="primary" :disabled="busy" @click="importDocs">导入未完成项</button>
        </template>
        <template v-if="panel === 'logout'">
          <h2>退出本机账号</h2>
          <p>有 {{ status.pending }} 篇待同步。退出后保留加密副本，下次登录同一账号可继续。</p>
          <button @click="panel = ''">取消</button><button @click="logout()">保留副本退出</button>
          <button v-if="!cloud||status.writable" class="primary" :disabled="syncing" @click="logout(true)">先同步再退出</button>
        </template>
        <template v-if="panel === 'remote'">
          <h2>模拟网页修改</h2>
          <p>这里编辑的是模拟端版本 {{ remote.version }}。恢复连接后会和本机稿进行三方合并。</p>
          <textarea v-model="remote.content" rows="12"></textarea
          ><button class="primary" @click="submitRemote">保存到模拟端</button>
        </template>
        <template v-if="panel === 'conflict' && preview">
          <h2>对照修改</h2>
          <section v-for="(c, i) in conflicts" :key="i">
            <strong>{{ i + 1 }} · {{ c.field }}</strong>
            <details>
              <summary>共同原文</summary>
              <pre>{{ c.base }}</pre>
            </details>
            <div class="sides">
              <button :class="{ active: choices[i] === 'local' }" @click="choose(i, 'local')">
                用本机
                <pre>{{ c.local || '（删除）' }}</pre>
              </button>
              <button :class="{ active: choices[i] === 'remote' }" @click="choose(i, 'remote')">
                {{cloud?'用网页端':'用模拟端'}}
                <pre>{{ c.remote || '（删除）' }}</pre>
              </button>
            </div>
            <button
              v-if="c.field === '正文'"
              :class="{ active: choices[i] === 'both' }"
              @click="choose(i, 'both')"
            >
              保留两段
            </button>
          </section>
          <p>合并预览 · 可在确认前编辑正文</p>
          <textarea
            rows="7"
            :disabled="conflicts.some((_, i) => !choices[i])"
            v-model="preview.content"
            @input="draftChanged"
          ></textarea>
          <button @click="closePanel">稍后处理</button>
          <button class="primary" :disabled="busy || conflicts.some((_, i) => !choices[i])" @click="resolve">
            保留原稿并保存合并结果
          </button>
        </template>
        <template v-if="panel === 'backups'">
          <h2>加密备份</h2>
          <p>点选备份查阅正文，可逐篇恢复为新笔记。现有笔记和待同步记录保持不变。</p>
          <p v-if="!archives.length">尚未创建备份</p>
          <button v-for="time in archives" :key="time" @click="readBackup(time)">
            {{ new Date(time).toLocaleString() }}
          </button>
        </template>
        <template v-if="panel === 'recoveries'"
          ><h2>可恢复的本机原稿</h2>
          <p v-if="!backups.length">暂无记录</p>
          <p v-for="(b, i) in backups" :key="i">
            {{ date(b.time) }} · {{ b.fields.title }}
            <button @click="restoreCopy(b.fields)">恢复为新笔记</button>
          </p>
        </template>
      </section>
    </div>
  </main>
</template>
