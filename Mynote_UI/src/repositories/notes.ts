import { noteApi } from '@/api'
import { getCode } from '@/api/http'
import type { NoteDetail } from '@/api/types'
import { merge, type Fields, type Choice } from '@/sync/merge'
import { ElMessageBox } from 'element-plus'

function snapshot(n: NoteDetail): Fields {
  return {
    title: n.title,
    content: n.content,
    folderId: String(n.folderId),
    noteType: n.noteType,
    tagNames: (n.tags ?? []).map((t) => t.name),
    top: !!n.top,
    deleted: false,
  }
}

export async function saveWebNote(
  original: NoteDetail,
  draft: Parameters<typeof noteApi.update>[1],
  current: () => boolean,
) {
  const id = original.id
  try {
    return await noteApi.update(id, { ...draft, baseRev: original.revision })
  } catch (e) {
    if (getCode(e) !== 4091 || !original.revision || !current()) throw e
    const latest = await noteApi.detail(id)
    const base = snapshot(original)
    const local = {
      ...base,
      title: draft.title ?? base.title,
      content: draft.content ?? base.content,
      noteType: draft.noteType ?? base.noteType,
      tagNames: draft.tagNames ?? base.tagNames,
    }
    const remote = snapshot(latest)
    const choices: Choice[] = []
    for (const diff of merge(base, local, remote).conflicts) {
      if (!current()) throw e
      try {
        await ElMessageBox.confirm(
          '本机稿「' + diff.local + '」　云端稿「' + diff.remote + '」',
          diff.field + '有不同修改',
          { confirmButtonText: '用本机', cancelButtonText: '用云端', distinguishCancelAndClose: true },
        )
        choices.push('local')
      } catch (action) {
        if (action !== 'cancel') throw e
        choices.push('remote')
      }
    }
    if (!current()) throw e
    const { fields } = merge(base, local, remote, choices)
    if (
      fields.content === remote.content &&
      fields.title === remote.title &&
      fields.noteType === remote.noteType &&
      JSON.stringify(fields.tagNames) === JSON.stringify(remote.tagNames)
    )
      return latest
    return noteApi.update(id, {
      ...draft,
      baseRev: latest.revision,
      content: fields.content,
      title: fields.title,
      tagNames: fields.tagNames,
      noteType: fields.noteType,
    })
  }
}
