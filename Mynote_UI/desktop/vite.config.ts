import { defineConfig, normalizePath } from 'vite'
import { join, resolve } from 'node:path'
import vue from '@vitejs/plugin-vue'
import { copyFileSync, mkdirSync, readdirSync } from 'node:fs'

// Windows 构建目录含中文时，Node 22 的 cpSync 递归复制可能报 EIO。
function copyEditorAssets(source: string, target: string) {
  mkdirSync(target, { recursive: true })
  for (const entry of readdirSync(source, { withFileTypes: true })) {
    const from = join(source, entry.name)
    const to = join(target, entry.name)
    if (entry.isDirectory()) copyEditorAssets(from, to)
    else if (entry.isFile()) copyFileSync(from, to)
  }
}

export default defineConfig({
  resolve: {
    alias: {
      '@/api/http': normalizePath(resolve('bridge.ts')),
      '@/stores/user': normalizePath(resolve('bridge.ts')),
      '@': resolve('../src'),
    },
  },
  plugins: [
    {
      name: 'desktop-api',
      enforce: 'pre',
      resolveId(id, importer) {
        if (
          id === '@/api/http' ||
          id === '@/stores/user' ||
          (id === './http' && importer?.replaceAll('\\', '/').includes('/src/api/'))
        )
          return normalizePath(resolve('bridge.ts'))
      },
    },
    vue(),
    {
      name: 'local-vditor',
      generateBundle() {
        const modules = [...this.getModuleIds()]
        if (modules.filter((id) => normalizePath(id).endsWith('/desktop/bridge.ts')).length !== 1)
          this.error('桌面账号桥接必须是单实例')
        for (const id of modules) {
          if (/\/src\/(api\/http|stores\/user)\.ts$/.test(id.replaceAll('\\', '/')))
            this.error('桌面构建禁止引入网页令牌管理')
        }
      },
      closeBundle() {
        copyEditorAssets('../node_modules/vditor/dist', 'dist/vditor/dist')
        copyFileSync('../public/font-licenses.txt', 'dist/font-licenses.txt')
      },
    },
  ],
})
