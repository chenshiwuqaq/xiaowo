<script setup lang="ts">
import {computed,onBeforeUnmount,onMounted,ref} from 'vue'
import {folderApi} from '@/api'
import type {FolderNode} from '@/api/types'
import {platform,type Draft,type Saved,type Target,type Platform} from '@/api/platform'
import {useUserStore} from '@/stores/user'
import {getCode} from '@/api/http'
const props=defineProps<{id:number;plan:Platform;revision:string;account?:string;from:string;items:Draft[];editor?:boolean}>()
const emit=defineEmits<{back:[];insert:[text:string];expired:[]}>()
const rows=ref(props.items.map(d=>({...d,operation:crypto.randomUUID(),saved:0,issue:'',duplicate:0})))
type Row=typeof rows.value[number]
const actions=computed(()=>props.plan.actions.filter(a=>a.from===props.from))
const create=computed(()=>actions.value.find(a=>a.type==='notes.previewCreate'))
const append=computed(()=>actions.value.find(a=>a.type==='notes.previewAppend'))
const adding=ref(!create.value), busy=ref(false), issue=ref(''), folder=ref(0), target=ref<Target>()
const targets=ref<Target[]>([]),folders=ref<{id:number;name:string}[]>([])
const key='plugin-folder:'+useUserStore().profile?.id+':'+props.id
let stopped=false
onBeforeUnmount(()=>stopped=true)
function flatten(nodes:FolderNode[],path=''){
  for(const n of nodes){
    folders.value.push({id:n.id,name:path+n.name})
    flatten(n.children??[],path+n.name+' / ')
  }
}
async function refresh(){
  issue.value=''
  target.value=undefined
  try{
    if(adding.value&&append.value)targets.value=await platform.targets(props.id)
    else if(create.value){
      folders.value=[]
      flatten(await folderApi.tree())
      const previous=Number(localStorage.getItem(key))
      if(folders.value.some(f=>f.id===previous))folder.value=previous
    }
  }catch(e){issue.value=(e as Error).message}
}
onMounted(refresh)
function changed(r:Row){r.operation=crypto.randomUUID();r.duplicate=0;r.issue=''}
function reset(){rows.value.filter(r=>!r.saved).forEach(changed)}
async function save(list:Row[],another=false){
  if(busy.value||adding.value&&!target.value)return
  const action=adding.value?append.value:create.value
  if(!action)return
  busy.value=true
  stopped=false
  try{
    for(const r of list){
      if(stopped||r.saved)continue
      r.issue=''
      try{
        const result=await platform.run<Saved>(props.id,'save',{action:action.id,revision:props.revision,account:props.account,
          operation:r.operation,title:r.title,content:r.content,folderId:folder.value,source:r.source,another,
          target:adding.value?target.value?.id:undefined,baseRev:adding.value?target.value?.revision:undefined})
        if(result.duplicate)r.duplicate=result.noteId
        else {
          r.saved=result.noteId
          r.duplicate=0
          if(!adding.value){
            try { localStorage.setItem(key,String(folder.value)) } catch { /* Directory memory is optional. */ }
          }
        }
      }catch(e){
        if(getCode(e)===404 && props.account){emit('expired');return}
        if(getCode(e)===4091){
          await refresh()
          reset()
          r.issue='目标笔记有新修改，请重新选择目标、预览并确认。'
          return
        }
        r.issue=(e as Error).message
      }
    }
  }finally{busy.value=false}
}
</script>
<template>
  <section class="stack">
    <div class="row"><button class="btn btn--sm" :disabled="busy" @click="emit('back')">返回</button><h3>保存预览 · {{rows.length}} 篇</h3></div>
    <p class="muted">请检查外部文字与链接。确认保存后，正文将作为 Markdown 同步到当前账号。</p>
    <div class="row" v-if="create||append">
      <select v-if="create&&append&&rows.length===1" class="field" v-model="adding" :disabled="busy||!!rows[0]?.saved" @change="reset();refresh()" aria-label="写入方式">
        <option :value="false">创建新笔记</option><option :value="true">追加到已有笔记</option>
      </select>
      <select v-if="!adding" class="field grow" v-model="folder" :disabled="busy" aria-label="目标目录" @change="reset">
        <option :value="0">未分类</option><option v-for="f in folders" :key="f.id" :value="f.id">{{f.name}}</option>
      </select>
      <select v-else class="field grow" v-model="target" :disabled="busy" aria-label="目标笔记" @change="reset">
        <option :value="undefined">选择要追加的笔记</option><option v-for="n in targets" :key="n.id" :value="n">{{n.title}} · #{{n.id}} · 版本 {{n.revision}}</option>
      </select>
    </div>
    <p role="alert" v-if="issue">{{issue}} <button class="btn" @click="refresh">重试</button></p>
    <div v-for="(r,i) in rows" :key="i" class="stack preview">
      <input class="field" v-model="r.title" aria-label="笔记标题" maxlength="200" :disabled="busy||!!r.saved||adding" @input="changed(r)">
      <textarea class="field" v-model="r.content" aria-label="笔记正文" :rows="rows.length>1?6:9" :disabled="busy||!!r.saved" @input="changed(r)"></textarea>
      <p role="alert" v-if="r.issue">{{r.issue}}</p>
      <div class="row">
        <RouterLink v-if="r.saved||r.duplicate" class="btn" :to="{path:'/notes',query:{open:r.saved||r.duplicate}}">{{r.saved?'已保存 · 查看笔记':'此来源已导入 · 查看笔记'}}</RouterLink>
        <button v-if="!r.saved&&(create||append)" class="btn btn--primary" :disabled="busy||!r.content.trim()||(adding&&!target)" @click="save([r],!!r.duplicate)">
          {{r.duplicate?(adding?'仍然追加':'另存一篇'):r.issue?'重试':adding?'确认追加':'确认保存'}}
        </button>
        <button v-if="editor&&append" class="btn" :disabled="busy||!r.content.trim()" @click="emit('insert',r.content)">插入当前编辑器</button>
      </div>
    </div>
    <button v-if="rows.length>1&&!adding" class="btn btn--primary" :disabled="busy||rows.every(r=>r.saved||r.duplicate)" @click="save(rows.filter(r=>!r.duplicate))">确认分篇保存</button>
    <button v-if="busy" class="btn" @click="stopped=true">完成当前项后停止</button>
  </section>
</template>
<style scoped>
.preview{padding:14px;background:var(--paper-muted);border-radius:var(--r-md)}textarea{min-height:130px;resize:vertical;line-height:1.8}
</style>
