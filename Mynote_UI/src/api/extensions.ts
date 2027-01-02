import { del, download, get, post, put } from './http'

export interface ToolField {
  type?: string
  title?: string
  description?: string
  default?: unknown
  enum?: unknown[]
  minimum?: number
  maximum?: number
}

export interface ToolSchema {
  type?: string
  properties?: Record<string, ToolField>
  required?: string[]
  additionalProperties?: boolean
}

export interface ExtensionTool {
  outputSchema?: ToolSchema
  outputs?: import('./composition').Field[]
  name: string
  description: string
  inputSchema: ToolSchema
}

export interface ExtensionManifest {
  id: string
  version: string
  runtime: 'js' | 'mcp' | 'v2'
  platform?: import('./platform').Platform
  name: string
  description: string
  permissions: string[]
  endpoint?: string
  tools: ExtensionTool[]
}

export interface Connection { id:number; name:string; endpoint:string }
export interface Release {
  official?:boolean
  pluginId: string
  authorName: string
  enabled: boolean
  connectionId?: number
  id: number
  authorId: number
  mine: boolean
  published: boolean
  installed: boolean
  manifest: ExtensionManifest
  createdAt: string
  likeCount: number
  commentCount: number
  useCount: number
  liked: boolean
}

export interface ExtensionComment {
  id: number
  userId: number
  userName: string
  userAvatar?: string | null
  content: string
  createdAt: string
}

export interface ExtensionLikeState {
  liked: boolean
  likeCount: number
}

export interface RunLog {
  tool: string
  status: string
  createdAt: string
}

export const extensionApi = {
  windows: () => get<Release[]>('/extensions/windows'),
  window: (id:number,open:boolean) => put('/extensions/'+id+'/window',{open}),
  connections: () => get<Connection[]>('/extensions/connections'),
  connect: (name:string,endpoint:string) => post('/extensions/connections',{name,endpoint}),
  revoke: (id:number) => del('/extensions/connections/'+id),
  bind: (id:number,connectionId:number|null) => put('/extensions/'+id+'/binding',{connectionId}),
  enable: (id:number,enabled:boolean) => put('/extensions/'+id+'/enabled',{enabled}),
  simulate: (id:number,tool:string,args:unknown) => post('/extensions/'+id+'/simulate',{tool,args}),
  list: () => get<Release[]>('/extensions'),
  logs: () => get<RunLog[]>('/extensions/logs'),
  upload(file: File) {
    const data = new FormData()
    data.append('file', file)
    return post('/extensions/upload', data)
  },
  discover: (endpoint: string) => post<ExtensionTool[]>('/extensions/discover', { endpoint }, { timeout: 60000 }),
  register: (manifest: ExtensionManifest) => post('/extensions/mcp', manifest, { timeout: 60000 }),
  publish: (id: number, published: boolean) => put(`/extensions/${id}/publish`, { published }),
  install: (id: number, permissions: string[],digest?:string) => put(`/extensions/${id}/install`, { permissions,digest }),
  uninstall: (id: number) => del(`/extensions/${id}/install`),
  like: (id: number) => post<ExtensionLikeState>(`/extensions/${id}/like`),
  comments: (id: number) => get<ExtensionComment[]>(`/extensions/${id}/comments`),
  comment: (id: number, content: string) => post<ExtensionComment>(`/extensions/${id}/comments`, { content }),
  deleteComment: (commentId: number) => del<void>(`/extensions/comments/${commentId}`),
  removeRelease: (id: number) => del<void>(`/extensions/${id}`),
  async download(release: Release) {
    const { blob } = await download({ url: `/extensions/${release.id}/download` })
    if (blob.type.includes('json')) throw Error('无法下载插件包，请刷新后重试')
    const url = URL.createObjectURL(blob)
    const link = document.createElement('a')
    link.href = url
    link.download = `${release.manifest.id}-${release.manifest.version}.zip`
    link.click()
    setTimeout(() => URL.revokeObjectURL(url), 30000)
  },
}
