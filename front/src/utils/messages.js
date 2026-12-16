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

export function unescapeCQ(value) {
  return String(value ?? '')
    .replace(/&#91;/g, '[')
    .replace(/&#93;/g, ']')
    .replace(/&#44;/g, ',')
    .replace(/&amp;/g, '&')
}

const CQ_CODE = /\[CQ:([A-Za-z0-9_.-]+)((?:,[^\]]*)?)\]/g

/**
 * Older messages may have no structured segments. Recover them from the CQ
 * string instead of showing raw "[CQ:image,...]" text in the chat panel.
 */
export function parseCQMessage(rawMessage) {
  const raw = typeof rawMessage === 'string' ? rawMessage : ''
  if (!raw.includes('[CQ:')) return []
  const segments = []
  let cursor = 0
  for (const match of raw.matchAll(CQ_CODE)) {
    if (match.index > cursor) {
      segments.push({ type: 'text', data: { text: unescapeCQ(raw.slice(cursor, match.index)) } })
    }
    const data = {}
    const params = match[2] ? match[2].slice(1).split(',') : []
    for (const param of params) {
      const eq = param.indexOf('=')
      if (eq <= 0) continue
      data[param.slice(0, eq)] = unescapeCQ(param.slice(eq + 1))
    }
    segments.push({ type: match[1], data })
    cursor = match.index + match[0].length
  }
  if (cursor < raw.length) {
    segments.push({ type: 'text', data: { text: unescapeCQ(raw.slice(cursor)) } })
  }
  return segments
}

export function normalizeMessageSegments(message) {
  const segments = Array.isArray(message?.segments)
    ? message.segments.filter(segment => segment && typeof segment === 'object')
    : []
  if (segments.length) return segments
  if (typeof message?.message === 'string' && message.message.includes('[CQ:')) {
    return parseCQMessage(message.message)
  }
  return []
}

export function segmentData(segment) {
  return segment && segment.data && typeof segment.data === 'object' ? segment.data : {}
}

export function safeMediaUrl(value) {
  if (typeof value !== 'string') return ''
  const url = value.trim()
  return /^(https?:\/\/|data:image\/|blob:)/i.test(url) ? url : ''
}

export function safeLinkUrl(value) {
  if (typeof value !== 'string') return ''
  const url = value.trim()
  return /^https?:\/\//i.test(url) ? url : ''
}

export function isQqFace(segment) {
  if (segment?.type !== 'face') return false
  const rawId = segmentData(segment).id
  if (rawId === undefined || rawId === null || rawId === '') return false
  const id = Number(rawId)
  return Number.isInteger(id) && id >= 0 && id < 5000
}

export function faceImgUrl(id) {
  return `https://lib.stapxs.cn/download/stapxs-qq-lite/qq_emoji/${id}/apng/${id}.png`
}

export function isMarketFace(segment) {
  const data = segmentData(segment)
  return segment?.type === 'mface' || data.file === 'marketface' || data.emoji_id != null
}

/** Segments that may be rendered as a bitmap image. */
export function isImageSegment(segment) {
  if (segment?.type === 'mface') return true
  if (segment?.type !== 'image') return false
  const data = segmentData(segment)
  if (data.type === 'flash') return false
  return data.file !== 'marketface'
}

/**
 * Candidate URLs in preference order. The original URL is tried first, then
 * the thumbnail; the component advances on load error and finally shows a
 * readable fallback instead of a broken-image icon.
 */
export function imageCandidates(segment) {
  if (!isImageSegment(segment)) return []
  const data = segmentData(segment)
  const candidates = [
    safeMediaUrl(data.url),
    safeMediaUrl(segment?.url),
    safeMediaUrl(data.thumb),
    safeMediaUrl(data.thumbUrl),
    safeMediaUrl(segment?.thumb),
    safeMediaUrl(data.file),
  ]
  return [...new Set(candidates.filter(Boolean))]
}

export function imageSubType(segment) {
  const data = segmentData(segment)
  return data.subType ?? data.sub_type ?? 0
}

export function mediaUrl(segment, kind) {
  const data = segmentData(segment)
  if (kind === 'video') return safeMediaUrl(data.url) || safeMediaUrl(segment?.url)
  if (kind === 'record') return safeMediaUrl(data.url) || safeMediaUrl(segment?.url) || safeMediaUrl(data.path)
  return ''
}

export function videoPoster(segment) {
  const data = segmentData(segment)
  return safeMediaUrl(data.thumb) || safeMediaUrl(segment?.thumb)
}

export function linkUrl(segment) {
  const data = segmentData(segment)
  if (['share', 'music'].includes(segment?.type)) {
    return safeLinkUrl(data.url) || safeLinkUrl(data.jumpUrl)
  }
  if (segment?.type === 'file') return safeLinkUrl(data.url) || safeLinkUrl(segment?.url)
  if (segment?.type === 'location') return ''
  return ''
}

export function formatFileSize(bytes) {
  const value = Number(bytes)
  if (!Number.isFinite(value) || value <= 0) return ''
  if (value < 1024) return `${Math.round(value)}B`
  if (value < 1024 * 1024) return `${(value / 1024).toFixed(0)}K`
  if (value < 1024 * 1024 * 1024) return `${(value / (1024 * 1024)).toFixed(0)}M`
  return `${(value / (1024 * 1024 * 1024)).toFixed(1)}G`
}

export function parseJsonCard(segment) {
  const data = segmentData(segment)
  let payload = data.data ?? data.json_data ?? data.content
  if (typeof payload === 'string') {
    try { payload = JSON.parse(payload) } catch { payload = null }
  }
  if (!payload || typeof payload !== 'object') return {}
  const meta = payload.meta && typeof payload.meta === 'object' ? payload.meta : {}
  const detail = meta.detail_1 || meta.news || meta.detail_2 || Object.values(meta).find(v => v && typeof v === 'object') || {}
  const title = String(payload.prompt || detail.title || detail.desc || '').trim()
  const desc = String(detail.desc || detail.summary || '').trim()
  return {
    title,
    desc: desc && desc !== title ? desc : '',
    url: safeLinkUrl(detail.qqdocurl) || safeLinkUrl(detail.jumpUrl) || safeLinkUrl(detail.url),
    preview: safeMediaUrl(detail.preview) || safeMediaUrl(detail.icon),
  }
}

export function segmentText(segment) {
  if (!segment) return ''
  const d = segmentData(segment)
  switch (segment.type) {
    case 'text':
      return String(d.text ?? '')
    case 'image': {
      if (d.type === 'flash') return '[闪照]'
      if (isMarketFace(segment)) return '[商城表情]'
      const summary = String(d.summary ?? '').trim()
      return summary && summary !== '[图片]' ? `[图片: ${summary}]` : '[图片]'
    }
    case 'mface':
      return '[商城表情]'
    case 'face': {
      const id = Number(d.id)
      return Number.isFinite(id) ? `[表情#${id}]` : '[表情]'
    }
    case 'at': {
      if (d.qq === 'all') return '@全体成员'
      return `@${d.name || d.qq || '某人'}`
    }
    case 'reply':
      return '[回复]'
    case 'forward':
      return '[合并转发消息]'
    case 'file': {
      const name = d.name || d.file_name || d.file || '未命名文件'
      const size = formatFileSize(d.size ?? d.file_size)
      return `[文件: ${name}${size ? ` ${size}` : ''}]`
    }
    case 'video':
      return '[视频]'
    case 'record':
      return '[语音]'
    case 'poke':
      return '[戳了戳]'
    case 'dice':
      return '[骰子]'
    case 'rps':
      return '[猜拳]'
    case 'shake':
      return '[窗口抖动]'
    case 'share':
      return `[链接: ${d.title || d.url || ''}]`
    case 'location':
      return `[位置: ${d.title || d.address || ''}]`
    case 'music':
      return `[音乐: ${d.title || ''}]`
    case 'contact':
      return '[推荐联系人]'
    case 'json': {
      const card = parseJsonCard(segment)
      return card.title ? `[卡片: ${card.title}]` : '[卡片消息]'
    }
    case 'xml':
      return '[XML 消息]'
    case 'markdown':
      return '[Markdown]'
    default:
      return `[${segment.type || '?'}]`
  }
}
