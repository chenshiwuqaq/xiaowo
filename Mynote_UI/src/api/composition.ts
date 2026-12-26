import { ElMessageBox } from 'element-plus'
import { get, put } from './http'

export interface Field {
  key: string; label: string; type: string; description?: string
  open?: boolean; required?: boolean; source?: string; initial?: unknown
}
export interface Target { pluginId: string; toolKey: string; name: string; major: number }
export interface Variable { target: Target; outputKey: string; label: string; type: string }
export interface Step {
  stepId: string; op: string; arg?: string; label?: string
  target?: Target; bind: Record<string,string>
}
export interface Spec {
  version: number; inputs: Field[]; outputs: Field[]; steps: Step[]
  variables: Record<string,Variable>; original?: string; purpose?: string
}
export interface Tool {
  runtime: string; target: Target; author: string; version: string; kind: string
  enabled: boolean; connected: boolean; model: boolean; outbound: boolean
  access: string[]; inputs: Field[]; outputs: Field[]
}
export interface Grant { consumer:string; source:string; tool:string; field:string; policy:string }
export interface Bindings {runtime:string; variables:Record<string,Variable>;purpose?:string}
export const host = {
  bindings: () => get<Bindings[]>('/ai/tools/arguments'),
  bind: (data:Bindings) => put('/ai/tools/arguments',data),
  catalog: () => get<Tool[]>('/ai/tools/catalog'),
  grants: () => get<Grant[]>('/ai/tools/grants'),
  grant: (grant:Grant,allow:boolean) => put('/ai/tools/grants',{grant,allow}),
  affected: (id:string) => get<string[]>('/ai/tools/affected/'+id),
}
export async function impact(id?:string) {
  const items=id?await host.affected(id):[]
  return items.length?'\n受影响的插件和工作流\n'+items.join('、'):''
}
export async function checkImpact(id?:string) {
  const info=await impact(id)
  return !info || ElMessageBox.confirm(info+'。继续后可能需要重新绑定或授权。','依赖检查',
    {confirmButtonText:'继续',cancelButtonText:'取消'}).then(()=>true,()=>false)
}
export * from './flow'
