import { afterEach, describe, expect, it, vi } from 'vitest'
import { getAdminToken, request, setAdminToken } from './request'

function jsonResponse(body, status = 200) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

afterEach(() => {
  vi.useRealTimers()
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
  localStorage.clear()
})

describe('admin request wrapper', () => {
  it('unwraps Result.data and attaches the saved admin token', async () => {
    setAdminToken('secret-token')
    const fetchMock = vi.fn().mockResolvedValue(jsonResponse({ code: 200, data: { ok: true } }))
    vi.stubGlobal('fetch', fetchMock)

    await expect(request('/admin/example', { method: 'POST' })).resolves.toEqual({ ok: true })
    expect(getAdminToken()).toBe('secret-token')
    expect(fetchMock).toHaveBeenCalledWith('/admin/example', expect.objectContaining({
      method: 'POST',
      headers: expect.objectContaining({ 'X-Admin-Token': 'secret-token' }),
    }))
  })

  it('surfaces a backend business failure instead of returning undefined', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(jsonResponse({ code: 400, data: null, message: '配置无效' })))
    await expect(request('/admin/example')).rejects.toThrow('配置无效')
  })

  it('dispatches an unauthorized event for a 401 response', async () => {
    const listener = vi.fn()
    window.addEventListener('yuni:unauthorized', listener)
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(jsonResponse({ message: 'bad token' }, 401)))

    await expect(request('/admin/example')).rejects.toThrow('管理令牌缺失或无效')
    expect(listener).toHaveBeenCalledTimes(1)
    window.removeEventListener('yuni:unauthorized', listener)
  })

  it('reports malformed JSON cleanly', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response('<html>oops</html>', { status: 200 })))
    await expect(request('/admin/example')).rejects.toThrow('无法解析的响应')
  })

  it('turns an abandoned request into a readable timeout error', async () => {
    vi.useFakeTimers()
    vi.stubGlobal('fetch', vi.fn((_url, options) => new Promise((resolve, reject) => {
      options.signal.addEventListener('abort', () => reject(new DOMException('Aborted', 'AbortError')))
    })))
    const promise = request('/admin/slow', { timeout: 50 })
    const assertion = expect(promise).rejects.toMatchObject({ code: 'TIMEOUT' })
    await vi.advanceTimersByTimeAsync(60)
    await assertion
  })
})
