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
  name: string
  description: string
  inputSchema: ToolSchema
}

export interface ExtensionManifest {
  id: string
  version: string
  runtime: 'js' | 'mcp'
  name: string
  description: string
  permissions: string[]
  endpoint?: string
  tools: ExtensionTool[]
}

export interface Release {
  id: number
  authorId: number
  mine: boolean
  published: boolean
  installed: boolean
  manifest: ExtensionManifest
  createdAt: string
}

export interface RunLog {
  tool: string
  status: string
  createdAt: string
}

export const extensionApi = {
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
  install: (id: number, permissions: string[]) => put(`/extensions/${id}/install`, { permissions }),
  uninstall: (id: number) => del(`/extensions/${id}/install`),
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
