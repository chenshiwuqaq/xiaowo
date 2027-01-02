import {get,post,getCode} from './http'
import type { Release, ExtensionManifest } from './extensions'

export interface Page {
  type:'files'|'list'|'detail'|'form'
  title:string
  tool:string
  items:string
  key:string
  label:string
  subtitle:string
  body:string
  argument:string
  pageSize:number
  detail:string
  accept:string[]
  documents?:string[]
}
export interface Platform {
  digest:string
  minHostApi:number
  entries:{surface:string;context:string;page:string}[]
  pages:Record<string,Page>
  tools:{id:string;connection?:string;workflow:boolean}[]
  actions:{id:string;type:'notes.previewCreate'|'notes.previewAppend';from:string}[]
  services:Record<string,{id:string;version:number;operator:string;destination:string;retention:string;auth:string;settings?:string;hint:string;fingerprint:string}>
}
export interface Status {
  revision:string
  grantedAt:string
  documents:boolean
  connections:Record<string,{current?:string;accounts:{id:string;label:string;expires:number;savedId?:string}[]}>
  remembered?:Record<string,{id?:string;label?:string;invalid:boolean}>
  serverTime?:number
}
export interface Target {id:number; title:string; revision:string}
export interface Draft {title:string; content:string; source:string}
export interface Saved {noteId:number;duplicate:boolean}
const base=(id:number)=>'/extensions/'+id+'/platform'
async function run<T>(id:number,op:'connection'|'call'|'parse'|'save'|'pick',data:object,signal?:AbortSignal){
  try{return await post<T>(base(id)+'/'+op,data,{signal,timeout:60000})}
  catch(e){
    if(getCode(e)===1005 && String(e).includes('云端未接受请求')){
      const hints={connection:'连接未成功，请检查授权信息、服务设置和连接频率',call:'服务暂不可用，请稍后重试',parse:'文档无法解析，请检查格式和大小',save:'未能保存，请重新检查授权和目录',pick:'工作流输入已失效，请重新选择'}
      throw Error(hints[op])
    }
    throw e
  }
}
export const platform={
  status:(id:number)=>get<Status>(base(id)),
  targets:(id:number)=>get<Target[]>(base(id)+'/targets'),
  run,
  inspect(file:File){
    const body=new FormData()
    body.append('file',file)
    return post<ExtensionManifest>('/extensions/inspect',body)
  },
}
export function disclosure(m:ExtensionManifest,prior?:Release) {
  const labels:Record<string,string>={'notes.create':'预览后新建笔记','notes.append':'追加到选定笔记','workflow.select':'在工作流中确认后传递本次选中的文字','files.select':'读取勾选的文件','files.parse':'单独确认后上传至栖迟解析'}
  const scopes=m.permissions.map(p=>(prior&&!prior.manifest.permissions.includes(p)?'新增 · ':'')+(labels[p]||p))
  for(const p of prior?.manifest.permissions??[]) if(!m.permissions.includes(p)) scopes.push('移除 · '+(labels[p]||p))
  for(const [key,s] of Object.entries(m.platform?.services??{})){
    const old=prior?.manifest.platform?.services[key]
    const retention=s.id==='qq-mail-reader'?'临时连接约 10 分钟。选择记住账号后，网站加密保存邮箱地址和授权码，跨设备自动重连。不会自动保存邮件。':s.retention
    scopes.push((prior&&old?.fingerprint!==s.fingerprint?'接收方变更 · ':'')+s.operator+' · '+s.destination+' · v'+s.version,retention)
  }
  return scopes.join('\n')
}
export function pluginLink(id:number,manage=false) {
  return {path:'/market',query:{panel:'installed',plugin:String(id),manage:manage?'1':undefined}}
}
