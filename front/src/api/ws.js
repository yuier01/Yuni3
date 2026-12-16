/**
 * Chat WebSocket singleton.
 *
 * The backend routes events by the subscription attached to each socket, so a
 * reconnect must replay every active subscription. Connection state is exposed
 * to the UI instead of only being logged to the browser console.
 */

let ws = null
let manuallyClosed = false
let reconnectAttempt = 0
let reconnectTimer = null
const listeners = new Map() // groupId -> Set<callback>
const statusListeners = new Set()
let status = 'idle' // idle | connecting | open | reconnecting | closed

function setStatus(next) {
  status = next
  for (const callback of statusListeners) callback(next)
}

export function getChatWsStatus() {
  return status
}

export function subscribeWsStatus(callback) {
  statusListeners.add(callback)
  callback(status)
  return () => statusListeners.delete(callback)
}

function send(payload) {
  if (ws && ws.readyState === WebSocket.OPEN) {
    ws.send(JSON.stringify(payload))
    return true
  }
  return false
}

function resubscribeAll() {
  for (const groupId of listeners.keys()) {
    send({ action: 'subscribe', group_id: groupId })
  }
}

function scheduleReconnect() {
  if (manuallyClosed || reconnectTimer) return
  const delay = Math.min(15000, 1000 * 2 ** reconnectAttempt)
  reconnectAttempt += 1
  setStatus('reconnecting')
  reconnectTimer = setTimeout(() => {
    reconnectTimer = null
    connectChatWs()
  }, delay)
}

export function connectChatWs() {
  manuallyClosed = false
  if (ws && (ws.readyState === WebSocket.OPEN || ws.readyState === WebSocket.CONNECTING)) return

  setStatus(reconnectAttempt > 0 ? 'reconnecting' : 'connecting')
  const protocol = location.protocol === 'https:' ? 'wss:' : 'ws:'
  ws = new WebSocket(`${protocol}//${location.host}/ws/chat`)

  ws.onopen = () => {
    reconnectAttempt = 0
    setStatus('open')
    resubscribeAll()
  }

  ws.onmessage = (event) => {
    let payload
    try {
      payload = JSON.parse(event.data)
    } catch {
      return
    }
    if (payload?.type !== 'new_message' || !payload.data) return
    const msg = payload.data
    const messageGroupId = payload.group_id ?? msg.group_id
    if (messageGroupId != null) {
      for (const callback of listeners.get(Number(messageGroupId)) || []) callback(msg)
      return
    }
    // Legacy backend payloads omit group_id; the server still only pushes to
    // sockets subscribed to that group, so each active subscription may receive it.
    for (const callbacks of listeners.values()) {
      for (const callback of callbacks) callback(msg)
    }
  }

  ws.onclose = () => {
    ws = null
    if (manuallyClosed) {
      setStatus('closed')
      return
    }
    scheduleReconnect()
  }

  ws.onerror = () => {
    // The browser closes a failed socket and triggers onclose, where reconnection
    // and UI state are handled once.
  }
}

export function disconnectChatWs() {
  manuallyClosed = true
  clearTimeout(reconnectTimer)
  reconnectTimer = null
  reconnectAttempt = 0
  listeners.clear()
  if (ws) {
    ws.onclose = null
    ws.onerror = null
    ws.close()
  }
  ws = null
  setStatus('closed')
}

/**
 * @param {number} groupId
 * @param {(message: object) => void} callback
 * @returns {() => void} unsubscribe
 */
export function subscribeGroup(groupId, callback) {
  connectChatWs()
  if (!listeners.has(groupId)) listeners.set(groupId, new Set())
  listeners.get(groupId).add(callback)
  send({ action: 'subscribe', group_id: groupId })
  return () => {
    const callbacks = listeners.get(groupId)
    if (!callbacks) return
    callbacks.delete(callback)
    if (callbacks.size === 0) {
      listeners.delete(groupId)
      send({ action: 'unsubscribe', group_id: groupId })
    }
  }
}
