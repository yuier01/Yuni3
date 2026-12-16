import { describe, expect, it } from 'vitest'
import { formatMessageTime, isSameMessage, withMessageKey } from './messages'

describe('message helpers', () => {
  it('uses backend message id when present', () => {
    expect(withMessageKey({ message_id: 42 })._key).toBe('id:42')
  })

  it('keeps identical same-second messages distinct', () => {
    const message = { time: '2026-12-16 00:00:00', sender_name: 'xcw', message: '相同', segments: [] }
    const first = withMessageKey(message, 'slot-1')
    const second = withMessageKey(message, 'slot-2')
    expect(first._key).not.toBe(second._key)
  })

  it('formats backend timestamps safely', () => {
    expect(formatMessageTime('2026-12-16 00:02:25')).toBe('12-16 00:02')
    expect(formatMessageTime('')).toBe('--:--')
    expect(formatMessageTime(null)).toBe('--:--')
  })

  it('deduplicates overlapping history and live copies by message id', () => {
    const history = { message_id: 1983527052, time: '2026-12-16 00:02:48', message: '原文', segments: [] }
    const live = { message_id: '1983527052', time: '2026-12-16 00:02:49', message: '格式略有差异', segments: [{ type: 'text' }] }
    expect(isSameMessage(history, live)).toBe(true)
    expect(isSameMessage(history, { ...live, message_id: 1983527053 })).toBe(false)
  })

  it('falls back to content comparison for legacy messages without ids', () => {
    const base = { time: '2026-12-16 00:02:48', sender_name: 'xcw', message: '同一内容', segments: [] }
    expect(isSameMessage(base, { ...base })).toBe(true)
    expect(isSameMessage(base, { ...base, time: '2026-12-16 00:02:49' })).toBe(false)
  })
})
