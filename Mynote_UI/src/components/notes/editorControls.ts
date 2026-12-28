// Vditor mutates toolbar entries. Give every editor its own instance.
export function editorControls() {
  return {
    toolbar: [
      'headings',
      'bold',
      'italic',
      'strike',
      'link',
      '|',
      'list',
      'ordered-list',
      'check',
      'quote',
      'line',
      'code',
      'inline-code',
      'table',
      '|',
      'undo',
      'redo',
      '|',
      'edit-mode',
      'both',
      '|',
      'upload',
      'fullscreen',
    ],
    toolbarConfig: { pin: true },
    counter: { enable: true, type: 'markdown' as const },
    undoDelay: 800,
  }
}
