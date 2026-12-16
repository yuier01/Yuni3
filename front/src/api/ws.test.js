import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

class FakeWebSocket {
  static CONNECTING = 0
  static OPEN = 1
  static CLOSED = 3
  static instances = []

  constructor(url) {
    this.url = url
    this.readyState = FakeWebSocket.CONNECTING
    this.send = vi.fn()
    this.close = vi.fn(() => { this.readyState = FakeWebSocket.CLOSED })
    this.onopen = null
    this.onmessage = null
    this.onclose = null
    this.onerror = null
    FakeWebSocket.instances.push(this)
  }

  open() {
    this.readyState = FakeWebSocket.OPEN
    this.onopen?.()
  }

  serverClose() {
    this.readyState = FakeWebSocket.CLOSED
    this.onclose?.({ code: 1006 })
  }
}

beforeEach(() => {
  vi.resetModules()
  vi.useFakeTimers()
  FakeWebSocket.instances = []
  vi.stubGlobal('WebSocket', FakeWebSocket)
})

afterEach(() => {
  vi.clearAllTimers()
  vi.useRealTimers()
  vi.unstubAllGlobals()
})

describe('chat websocket manager', () => {
  it('subscribes on open and forwards mapped live messages', async () => {
    const ws = await import('./ws')
    ws.connectChatWs()
    const socket = FakeWebSocket.instances[0]
    const callback = vi.fn()
    ws.subscribeGroup(876900675, callback)
    socket.open()

    expect(socket.send).toHaveBeenCalledWith(JSON.stringify({ action: 'subscribe', group_id: 876900675 }))
    socket.onmessage({ data: JSON.stringify({ type: 'new_message', data: { message: 'hello' } }) })
    expect(callback).toHaveBeenCalledWith({ message: 'hello' })

    ws.disconnectChatWs()
  })

  it('reconnects after an unexpected close and replays active subscriptions', async () => {
    const ws = await import('./ws')
    ws.connectChatWs()
    const first = FakeWebSocket.instances[0]
    const callback = vi.fn()
    ws.subscribeGroup(876900675, callback)
    first.open()
    first.send.mockClear()

    first.serverClose()
    expect(ws.getChatWsStatus()).toBe('reconnecting')

    await vi.advanceTimersByTimeAsync(1000)
    const second = FakeWebSocket.instances[1]
    expect(second).toBeDefined()
    second.open()
    expect(second.send).toHaveBeenCalledWith(JSON.stringify({ action: 'subscribe', group_id: 876900675 }))

    ws.disconnectChatWs()
  })
})
