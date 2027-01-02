// IMAP UIDs increase within one open mailbox. Never infer delivery from the message count.
export function mailUpdates(previous: number | undefined, messages: Record<string, unknown>[]) {
  const ids = messages.map(m => Number(m.uid)).filter(id => Number.isSafeInteger(id) && id > 0)
  return {
    latest: Math.max(previous ?? 0, ...ids),
    arrivals: previous === undefined ? [] : ids.filter(id => id > previous),
  }
}
