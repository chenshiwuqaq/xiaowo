import type { Release } from '@/api/extensions'

/** 同一插件（authorId + manifest.id）的所有版本，以及当前选中的版本。 */
export interface ExtensionGroup {
  key: string
  release: Release
  versions: Release[]
  current?: Release
}

/** 版本号比较：返回值 > 0 表示 b 比 a 新（保留原 ExtensionCenter 的语义）。 */
export function compareVersions(a: Release, b: Release): number {
  const left = a.manifest.version.split('.').map(Number)
  const right = b.manifest.version.split('.').map(Number)
  for (let i = 0; i < 3; i++) {
    const delta = (right[i] ?? 0) - (left[i] ?? 0)
    if (delta) return delta
  }
  return b.id - a.id
}

export function groupReleases(
  releases: Release[],
  chosen: Record<string, number>,
  options: { mineOnly?: boolean; runtime?: 'js' | 'mcp' | 'v2'; query?: string; installedOnly?: boolean } = {},
): ExtensionGroup[] {
  const all = new Map<string, Release[]>()
  const keyword = (options.query ?? '').trim().toLowerCase()
  for (const release of releases) {
    if (options.mineOnly && !release.mine) continue
    if (options.runtime && release.manifest.runtime !== options.runtime) continue
    const key = release.authorId + ':' + release.manifest.id
    if (!all.has(key)) all.set(key, [])
    all.get(key)!.push(release)
  }
  return Array.from(all, ([key, items]) => {
    const versions = [...items].sort(compareVersions)
    const current = versions.find((v) => v.installed)
    const release = versions.find((v) => v.id === chosen[key]) ?? versions[0]!
    const matches = (group: Release[]) =>
      !keyword ||
      group.some(({ manifest: m }) =>
        [m.id, m.name, m.description, m.runtime, ...m.tools.flatMap((t) => [t.name, t.description])]
          .join(' ')
          .toLowerCase()
          .includes(keyword),
      )
    return { key, release, versions, current, ok: matches(versions) && (!options.installedOnly || Boolean(current)) }
  })
    .filter((g) => g.ok)
    .map(({ key, release, versions, current }) => ({ key, release, versions, current }))
}
