export function getMessageId(message) {
  const id = message?.message_id ?? message?.messageId
  return id === undefined || id === null || id === '' ? null : id
}

/**
 * OneBot message ids are authoritative. The composite fallback keeps older
 * backends (and synthetic messages without ids) usable without collapsing
 * identical messages sent in the same second.
 */
export function withMessageKey(message, fallbackKey = '') {
  const messageId = getMessageId(message)
  const fingerprint = [
    message?.time || '',
    message?.sender_name || '',
    message?.message || '',
    JSON.stringify(message?.segments || []),
    fallbackKey,
  ].join('|')
  return { ...message, _key: messageId !== null ? `id:${messageId}` : `local:${fingerprint}` }
}

export function isSameMessage(a, b) {
  const aId = getMessageId(a)
  const bId = getMessageId(b)
  if (aId !== null && bId !== null) return String(aId) === String(bId)
  return a?.time === b?.time
    && a?.sender_name === b?.sender_name
    && a?.message === b?.message
    && JSON.stringify(a?.segments || []) === JSON.stringify(b?.segments || [])
}

export function formatMessageTime(value) {
  if (!value || typeof value !== 'string') return '--:--'
  // Backend format: yyyy-MM-dd HH:mm:ss. Keep date for cross-day history.
  return value.length >= 16 ? value.slice(5, 16) : value
}
