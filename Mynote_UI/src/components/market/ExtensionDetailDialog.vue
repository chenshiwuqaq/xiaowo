<script setup lang="ts">
import { exampleValue } from '@/api/flow'
import {disclosure,pluginLink} from '@/api/platform'
import {useRouter} from 'vue-router'
import {usePluginWindows} from './pluginWindows'
import { impact } from '@/api/composition'
import { computed, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { extensionApi, type ExtensionComment, type Release } from '@/api/extensions'
import { useUserStore } from '@/stores/user'

const props = defineProps<{ release: Release | null; interactive: boolean }>()
const emit = defineEmits<{ close: []; changed: [] }>()

const userStore = useUserStore()
const comments = ref<ExtensionComment[]>([])
const loading = ref(false)
const issue = ref('')
const text = ref('')
const sending = ref(false)
const likeBusy = ref(false)
const deletingId = ref<number | null>(null)
const liked = ref(false)
const likeCount = ref(0)

const router=useRouter()
const windows=usePluginWindows()
const installing=ref(false)
const mockArgs=ref('{}'), output=ref('')
async function install(r:Release){
  if(installing.value)return
  installing.value=true
  try{
    const prior=(await extensionApi.list()).find(x=>x.installed&&x.pluginId===r.pluginId)
    const msg=[prior?'当前版本 '+prior.manifest.version:'',r.manifest.name+' · v'+r.manifest.version,r.authorName,r.manifest.endpoint,
      disclosure(r.manifest,prior)||'无额外权限',r.manifest.runtime==='mcp'?'请在服务连接中绑定你自己的 MCP 地址。':'',
      await impact(r.pluginId)].filter(Boolean).join('\n')
    if(!await ElMessageBox.confirm(msg,'核对版本与权限',{confirmButtonText:'授权并安装',cancelButtonText:'取消',customClass:'plugin-preview'}).then(()=>true,()=>false))return
    await extensionApi.install(r.id,r.manifest.permissions,r.manifest.platform?.digest)
    ElMessage.success(r.manifest.runtime==='mcp'?'已安装，请绑定个人连接':'已安装')
    emit('changed');emit('close')
    if(prior)windows?.close(prior.id,false)
    if(r.manifest.platform?.entries.some(e=>e.surface==='library')){
      if(windows)windows.open({...r,installed:true,enabled:true})
      else void router.push(pluginLink(r.id))
    }
  }catch(e){ElMessage.error((e as Error).message)}finally{installing.value=false}
}
async function simulate(r:Release,tool:string){
  try{output.value=JSON.stringify(await extensionApi.simulate(r.id,tool,JSON.parse(mockArgs.value)),null,2)}
  catch(e){output.value=(e as Error).message}
}
const currentUserId = computed(() => userStore.profile?.id ?? null)
const canDelete = (c: ExtensionComment) =>
  currentUserId.value != null && (c.userId === currentUserId.value || props.release?.authorId === currentUserId.value)

function initials(name?: string | null) {
  return name ? name.slice(0, 1) : '友'
}

function avatarUrl(raw?: string | null) {
  if (!raw) return ''
  return raw.startsWith('http') || raw.startsWith('/upload') ? raw : `/upload/${raw}`
}

function date(raw?: string | null) {
  return raw ? raw.replace('T', ' ').slice(0, 16) : ''
}

async function loadComments() {
  if (!props.release) return
  loading.value = true
  issue.value = ''
  try {
    comments.value = await extensionApi.comments(props.release.id)
  } catch (error) {
    issue.value = error instanceof Error ? error.message : '评论加载失败'
    comments.value = []
  } finally {
    loading.value = false
  }
}

watch(
  () => props.release?.id,
  (id) => {
    mockArgs.value='{}';output.value=''
    comments.value = []
    issue.value = ''
    text.value = ''
    if (id == null) return
    liked.value = Boolean(props.release?.liked)
    likeCount.value = props.release?.likeCount ?? 0
    void loadComments()
  },
  { immediate: true },
)

async function toggleLike() {
  if (!props.release || likeBusy.value || !props.interactive) return
  likeBusy.value = true
  try {
    const state = await extensionApi.like(props.release.id)
    liked.value = state.liked
    likeCount.value = state.likeCount
    emit('changed')
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '操作失败')
  } finally {
    likeBusy.value = false
  }
}

async function submitComment() {
  if (!props.release) return
  const content = text.value.trim()
  if (!content) {
    ElMessage.warning('先写点评论内容')
    return
  }
  sending.value = true
  try {
    const created = await extensionApi.comment(props.release.id, content)
    comments.value.unshift(created)
    text.value = ''
    emit('changed')
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '评论失败')
  } finally {
    sending.value = false
  }
}

async function removeComment(comment: ExtensionComment) {
  try {
    await ElMessageBox.confirm('确定删除这条评论？', '删除评论', { type: 'warning' })
  } catch {
    return
  }
  deletingId.value = comment.id
  try {
    await extensionApi.deleteComment(comment.id)
    comments.value = comments.value.filter((c) => c.id !== comment.id)
    emit('changed')
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '删除失败')
  } finally {
    deletingId.value = null
  }
}
</script>

<template>
  <div v-if="release" class="overlay" @click.self="emit('close')">
    <div class="dialog card anim-pop" role="dialog" aria-modal="true" :aria-label="`${release.manifest.name} 评论与详情`">
      <button class="dialog__close" type="button" aria-label="关闭" @click="emit('close')">×</button>
      <header class="head">
        <div class="head__title">
          <h2>{{ release.manifest.name }}</h2>
          <div class="chips">
            <span class="chip chip--brand">{{ release.manifest.platform ? '站内插件 V2' : release.manifest.runtime === 'mcp' ? 'MCP' : 'JavaScript' }}</span>
            <span class="chip">{{ release.manifest.id }}</span>
            <span class="chip">v{{ release.manifest.version }}</span>
          </div>
        </div>
        <p class="muted desc">{{ release.manifest.description }}</p>
        <p v-if="release.manifest.endpoint" class="endpoint">{{ release.manifest.endpoint }}</p>
        <div class="stats">
          <span>❤ {{ likeCount }}</span>
          <span>💬 {{ comments.length }}</span>
          <span>⬇ {{ release.useCount }} 人使用</span>
        </div>
      </header>

      <section class="comments">
        <p v-if="release.manifest.platform" style="white-space:pre-line">{{disclosure(release.manifest)}}</p>
        <p v-else>{{release.authorName}} · {{release.manifest.permissions.join('、')||'仅处理输入'}} · {{release.manifest.runtime==='mcp'?'使用个人连接，确认后联网':'受限执行器'}}</p>
        <p class="muted">在「已安装」中选择版本并重新授权。依赖与输入输出如下。</p>
        <details v-for="t in release.manifest.tools" :key="t.name"><summary>{{t.name}} · {{t.description}}</summary>
          <p>开放字段 · {{t.outputs?.filter(f=>f.open).map(f=>f.label).join('、')||'无'}}</p>
          <p>格式示例（未运行） · {{Object.entries(t.inputSchema.properties??{}).map(([key,f])=>key+' = '+exampleValue(f.type)).join('，')||'无需参数'}} → {{t.outputs?.map(f=>f.label+' = '+exampleValue(f.type)).join('，')||'「工具返回的文本」'}}</p>
          <pre style="white-space:pre-wrap">{{JSON.stringify(t.inputSchema,null,2)}}</pre>
          <template v-if="release.mine&&release.manifest.runtime==='js'">
            <textarea v-model="mockArgs" class="field" aria-label="模拟参数 JSON"></textarea>
            <button type="button" class="btn btn--sm" @click="simulate(release,t.name)">试运行</button>
            <pre style="white-space:pre-wrap">{{output}}</pre>
          </template>
        </details>
      </section>
      <div class="like-line">
        <button v-if="release.published||release.mine" class="btn btn--sm btn--primary" :disabled="installing" @click="install(release)">{{release.installed?'重新授权':'安装此版本'}}</button>
        <button class="btn btn--sm" @click="extensionApi.download(release)">下载检查</button>
        <button type="button" class="btn btn--sm" :disabled="likeBusy || !interactive" @click="toggleLike">
          {{ liked ? '取消爱心' : '点爱心' }}
        </button>
        <span v-if="!interactive" class="muted tiny">该插件尚未公开发布，公开发布后才能收到爱心和评论。</span>
      </div>

      <section class="comments">
        <h3>评论 · {{ comments.length }}</h3>
        <p v-if="loading" class="muted tiny">加载评论…</p>
        <p v-else-if="issue" class="muted tiny" role="alert">{{ issue }}</p>
        <template v-else>
          <template v-if="interactive">
            <div class="compose">
              <textarea v-model="text" class="field" rows="2" maxlength="1000" placeholder="说点什么……"></textarea>
              <button type="button" class="btn btn--primary btn--sm" :disabled="sending" @click="submitComment">
                {{ sending ? '发送中…' : '发表评论' }}
              </button>
            </div>
          </template>
          <p v-if="!comments.length" class="muted tiny">还没有评论。</p>
          <ul v-else class="list">
            <li v-for="comment in comments" :key="comment.id" class="comment">
              <img v-if="avatarUrl(comment.userAvatar)" class="avatar" :src="avatarUrl(comment.userAvatar)" :alt="comment.userName" />
              <span v-else class="avatar avatar--fallback">{{ initials(comment.userName) }}</span>
              <div class="comment__main">
                <div class="comment__head">
                  <strong>{{ comment.userName }}</strong>
                  <span class="muted tiny">{{ date(comment.createdAt) }}</span>
                  <button
                    v-if="canDelete(comment)"
                    type="button"
                    class="mini"
                    :disabled="deletingId === comment.id"
                    @click="removeComment(comment)"
                  >
                    删除
                  </button>
                </div>
                <p class="comment__text">{{ comment.content }}</p>
              </div>
            </li>
          </ul>
        </template>
      </section>
    </div>
  </div>
</template>

<style scoped>
.overlay {
  position: fixed;
  inset: 0;
  z-index: 70;
  display: grid;
  place-items: center;
  padding: var(--sp-4);
  background: color-mix(in srgb, #2b1a12 34%, transparent);
  backdrop-filter: blur(2px);
}

.dialog {
  position: relative;
  width: min(640px, 100%);
  max-height: 80vh;
  overflow-y: auto;
  padding: var(--sp-5);
  overflow-wrap: anywhere;
}

.dialog__close {
  position: absolute;
  top: var(--sp-3);
  right: var(--sp-3);
  width: 30px;
  height: 30px;
  border: 0;
  border-radius: var(--r-md);
  background: transparent;
  color: var(--ink-3);
  font-size: 22px;
  line-height: 1;
  cursor: pointer;
}

.dialog__close:hover {
  background: var(--brand-soft);
  color: var(--brand-text);
}

.head {
  display: grid;
  gap: 6px;
  padding-right: 32px;
}

.head__title h2 {
  font-size: 18px;
}

.chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 4px;
}

.desc {
  margin: 0;
  font-size: 13px;
  line-height: 1.7;
}

.endpoint {
  margin: 0;
  padding: 8px;
  border-radius: var(--r-md);
  background: var(--paper-muted);
  font-size: 12px;
  white-space: pre-wrap;
}

.stats {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  margin-top: 4px;
  color: var(--ink-2);
  font-size: 12.5px;
}

.like-line {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-top: var(--sp-3);
}

.comments {
  margin-top: var(--sp-4);
  display: grid;
  gap: var(--sp-2);
}

.comments h3 {
  font-size: 14px;
}

.compose {
  display: grid;
  gap: var(--sp-2);
}

.compose textarea {
  height: auto;
  min-height: 64px;
  resize: vertical;
}

.list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: grid;
  gap: var(--sp-3);
}

.comment {
  display: flex;
  gap: var(--sp-2);
  align-items: flex-start;
}

.avatar {
  width: 30px;
  height: 30px;
  border-radius: 50%;
  object-fit: cover;
  flex: none;
}

.avatar--fallback {
  display: grid;
  place-items: center;
  background: var(--brand-soft-strong);
  color: var(--brand-text);
  font-size: 12px;
  font-weight: 700;
}

.comment__main {
  min-width: 0;
  flex: 1;
}

.comment__head {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 8px;
}

.comment__head strong {
  font-size: 13px;
}

.comment__text {
  margin: 2px 0 0;
  font-size: 13px;
  line-height: 1.7;
  white-space: pre-wrap;
}

.mini {
  margin-left: auto;
  border: 0;
  background: transparent;
  color: var(--ink-3);
  font-size: 12px;
  cursor: pointer;
}

.mini:hover {
  color: var(--danger);
}

.tiny {
  font-size: 12px;
  line-height: 1.6;
}
</style>
