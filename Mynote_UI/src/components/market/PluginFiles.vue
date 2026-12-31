<script setup lang="ts">
import { computed, onBeforeUnmount, ref } from 'vue'
import { platform, type Page, type Draft } from '@/api/platform'
const props=defineProps<{id:number; revision:string; page:Page; pageId:string; parse:boolean}>()
const emit=defineEmits<{preview:[items:Draft[]]}>()
const directory='webkitdirectory' in document.createElement('input')
const documents=computed(()=>props.parse?props.page.documents??[]:[])
const formats=computed(()=>[...props.page.accept,...documents.value])
type Row={file:File;name:string;format:string;remote:boolean;checked:boolean;text?:string;error?:string}
const rows=ref<Row[]>([]), query=ref(''), hint=ref(''), merge=ref(false), busy=ref(false)
const filtered=computed(()=>rows.value.filter(r=>r.name.toLowerCase().includes(query.value.trim().toLowerCase())))
const selected=computed(()=>rows.value.filter(r=>r.checked))
const remote=computed(()=>selected.value.filter(r=>r.remote&&!r.text))
const ready=computed(()=>selected.value.filter(r=>r.text))
const count=computed(()=>selected.value.reduce((n,r)=>n+r.file.size,0))
const over=computed(()=>selected.value.length>40||count.value>24*1024*1024)
let task:AbortController|undefined
function cancel(){
  task?.abort()
  task=undefined
  busy.value=false
}
onBeforeUnmount(cancel)
function choose(e:Event){
  const input=e.target as HTMLInputElement
  const files=Array.from(input.files??[])
  input.value=''
  if(!files.length)return
  rows.value=[]
  query.value=''
  for(const file of files){
    const format=file.name.split('.').pop()!.toLowerCase()
    const remote=documents.value.includes(format)
    if(!formats.value.includes(format)||!file.size||file.size>(remote?4096:512)*1024)continue
    rows.value.push({file,name:file.webkitRelativePath||file.name,format,remote,checked:false})
    if(rows.value.length===1000)break
  }
  hint.value='本机筛选出 '+rows.value.length+' 个文件，跳过 '+(files.length-rows.value.length)+' 个。最多列出 1000 个。'
}
function clear(){
  cancel()
  rows.value=[]
  hint.value=query.value=''
}
async function preview(){
  if(!ready.value.length)return
  const items=ready.value.map(r=>({title:r.file.name.slice(0,200),content:r.text!,source:''}))
  for(const item of items){
    const hash=await crypto.subtle.digest('SHA-256',new TextEncoder().encode(item.title+'\n'+item.content))
    item.source=Array.from(new Uint8Array(hash),v=>v.toString(16).padStart(2,'0')).join('')
  }
  if(merge.value){
    const content=items.map(r=>r.title+'\n\n'+r.content).join('\n\n')
    if(content.length>524288){hint.value='合并后超过 524288 字符，请减少文件或分篇保存。';return}
    const digest=await crypto.subtle.digest('SHA-256',new TextEncoder().encode(items.map(i=>i.source).join(',')))
    emit('preview',[{title:'文件摘录 · '+items.length+' 份',source:Array.from(new Uint8Array(digest)).join('-'),content}])
  }else emit('preview',items)
}
async function read(row?:Row){
  if(over.value||busy.value)return
  const batch=row?[row]:selected.value.filter(r=>!r.text)
  const uploads=batch.filter(r=>r.remote)
  if(uploads.length&&!confirm('确认将以下文件发送至栖迟文档解析服务？仅提取文字。\n'+uploads.map(r=>r.name+' · '+r.file.size+' 字节').join('\n')))return
  const controller=task=new AbortController()
  busy.value=true
  try {
    for(const r of batch){
      r.error=''
      try {
        const raw=await r.file.arrayBuffer()
        if(controller.signal.aborted)return
        let text=''
        if(r.remote){
          let binary=''
          for(let i=0;i<raw.byteLength;i+=16384)binary+=String.fromCharCode(...new Uint8Array(raw.slice(i,i+16384)))
          text=await platform.run<string>(props.id,'parse',{revision:props.revision,page:props.pageId,format:r.format,bytes:btoa(binary),confirmed:true},controller.signal)
        }else{
          try{text=new TextDecoder('utf-8',{fatal:true}).decode(raw)}
          catch{text=new TextDecoder('gb18030',{fatal:true}).decode(raw)}
        }
        if(controller.signal.aborted)return
        if(!text.trim()||text.includes('\0'))throw Error('没有可读取的文字')
        r.text=text
      }catch(e){
        if(controller.signal.aborted)return
        r.error=(e as Error).message
      }
    }
    if(ready.value.length===selected.value.length)await preview()
  }finally{if(task===controller)cancel()}
}
</script>
<template>
  <section class="stack">
    <p class="muted">仅在本机筛选。勾选后可预览 {{page.accept.join('、')}}（每份 512 KiB 以内）。<template v-if="documents.length">{{documents.join('、')}} 需确认后发送至栖迟解析，每份限 4 MiB。</template></p>
    <div class="row">
      <label class="btn btn--primary">选择文件<input class="pick" type="file" multiple :disabled="busy" :accept="formats.map(v=>'.'+v).join(',')" @change="choose"></label>
      <label v-if="directory" class="btn">选择下载目录<input class="pick" type="file" webkitdirectory multiple :disabled="busy" @change="choose"></label>
      <button v-if="rows.length" class="btn" @click="clear">取消选择</button>
    </div>
    <p v-if="hint" role="status">{{hint}}</p>
    <template v-if="rows.length">
      <input v-model="query" class="field" type="search" placeholder="按文件名或路径筛选">
      <div class="file-list">
        <div class="row file" v-for="(r,i) in filtered" :key="i">
          <label class="grow"><input type="checkbox" v-model="r.checked" :disabled="busy"> {{r.name}}</label>
          <small>{{(r.file.size/1024).toFixed(1)}} KiB · {{r.text?'已读取':r.remote?'需要上传':'本机预览'}}</small>
          <span v-if="r.error" role="alert">{{r.error}} <button class="btn btn--sm" :disabled="busy||!r.checked" @click="read(r)">重试</button></span>
        </div>
        <p v-if="!filtered.length">没有匹配的文件</p>
      </div>
      <p>已选 {{selected.length}} 份 · {{(count/1048576).toFixed(2)}} MiB，单次最多 40 份、24 MiB。</p>
      <details open v-if="remote.length"><summary>待发送至栖迟文档解析服务 · {{remote.length}} 份</summary>
        <p v-for="r in remote" :key="r.name">{{r.name}} · {{r.file.size}} 字节</p>
      </details>
      <div class="row">
        <label><input type="radio" v-model="merge" :value="false"> 每个文件一篇</label>
        <label><input type="radio" v-model="merge" :value="true"> 合并为一篇</label>
        <button v-if="busy" class="btn" @click="cancel">停止读取</button>
        <button v-else class="btn btn--primary" :disabled="over||!selected.length" @click="read()">{{remote.length?'确认上传并预览':'预览所选文件'}}</button>
        <button v-if="ready.length&&ready.length!==selected.length" class="btn" :disabled="busy||over" @click="preview">仅预览已读取的 {{ready.length}} 份</button>
      </div>
    </template>
  </section>
</template>
<style scoped>
.pick{position:absolute;width:1px;height:1px;opacity:0}.btn:focus-within{outline:2px solid var(--brand-text)}
.file-list{max-height:36vh;overflow:auto}.file{padding:10px 2px;border-bottom:1px solid var(--paper-line)}
</style>
