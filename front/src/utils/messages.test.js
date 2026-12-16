import { describe, expect, it } from 'vitest'
import {
  formatFileSize,
  formatMessageTime,
  imageCandidates,
  isQqFace,
  isSameMessage,
  normalizeMessageSegments,
  parseCQMessage,
  parseJsonCard,
  segmentText,
  withMessageKey,
} from './messages'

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

  it('recovers structured segments from a legacy CQ code string', () => {
    const segments = parseCQMessage('看[CQ:image,file=a.jpg,url=https://example.test/a.jpg?x=1&amp;rkey=abc]图')
    expect(segments).toEqual([
      { type: 'text', data: { text: '看' } },
      { type: 'image', data: { file: 'a.jpg', url: 'https://example.test/a.jpg?x=1&rkey=abc' } },
      { type: 'text', data: { text: '图' } },
    ])
    expect(normalizeMessageSegments({ segments: [], message: '你好' })).toEqual([])
    expect(normalizeMessageSegments({ segments: [], message: '[CQ:face,id=13]' })[0].type).toBe('face')
  })

  it('orders image candidates and rejects unsafe URL schemes', () => {
    const segment = {
      type: 'image',
      data: { url: 'https://example.test/a.jpg', thumb: 'https://example.test/thumb.jpg', file: 'a.jpg' },
    }
    expect(imageCandidates(segment)).toEqual([
      'https://example.test/a.jpg',
      'https://example.test/thumb.jpg',
    ])
    expect(imageCandidates({ type: 'image', data: { url: 'javascript:alert(1)' } })).toEqual([])
    expect(imageCandidates({ type: 'image', data: { type: 'flash', url: 'https://example.test/a.jpg' } })).toEqual([])
    expect(imageCandidates({ type: 'mface', data: { url: 'https://example.test/emoji.gif' } }))
      .toEqual(['https://example.test/emoji.gif'])
  })

  it('renders readable fallbacks for richer message types', () => {
    expect(isQqFace({ type: 'face', data: { id: '5000' } })).toBe(false)
    expect(segmentText({ type: 'face', data: { id: '5000' } })).toBe('[表情#5000]')
    expect(segmentText({ type: 'image', data: { type: 'flash', url: 'https://example.test/a.jpg' } })).toBe('[闪照]')
    expect(segmentText({ type: 'mface', data: { url: 'https://example.test/e.gif' } })).toBe('[商城表情]')
    expect(segmentText({ type: 'at', data: { qq: 'all' } })).toBe('@全体成员')
    expect(segmentText({ type: 'file', data: { name: 'demo.zip', file_size: '2048' } })).toBe('[文件: demo.zip 2K]')
    expect(segmentText({ type: 'reply', data: { id: '1' } })).toBe('[回复]')
    expect(formatFileSize(1536)).toBe('2K')
    expect(formatFileSize('')).toBe('')
  })

  it('extracts readable title, description and link from a JSON card', () => {
    const payload = {
      prompt: '[QQ小程序] 示例卡片',
      meta: { detail_1: { title: '示例标题', desc: '示例摘要', qqdocurl: 'https://example.test/card' } },
    }
    const card = parseJsonCard({ type: 'json', data: { data: JSON.stringify(payload) } })
    expect(card).toMatchObject({
      title: '[QQ小程序] 示例卡片',
      desc: '示例摘要',
      url: 'https://example.test/card',
    })
    expect(segmentText({ type: 'json', data: { data: JSON.stringify(payload) } })).toBe('[卡片: [QQ小程序] 示例卡片]')
  })
})
