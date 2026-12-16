const BASE = ''
const TOKEN_KEY = 'yuni.admin.token'
const DEFAULT_TIMEOUT = 15000

export function getAdminToken() {
  return localStorage.getItem(TOKEN_KEY) || ''
}

export function setAdminToken(token) {
  const value = (token || '').trim()
  if (value) localStorage.setItem(TOKEN_KEY, value)
  else localStorage.removeItem(TOKEN_KEY)
}

/**
 * 用受保护的管理接口验证候选令牌。只有验证成功才应保存令牌并进入面板。
 */
export async function verifyAdminToken(token) {
  setAdminToken(token)
  try {
    await request('/admin/adapter/list', { method: 'POST', body: '{}', timeout: 8000 })
    return true
  } catch (error) {
    setAdminToken('')
    throw error
  }
}

/**
 * 统一请求封装。
 * - 自动拼接 Content-Type: application/json
 * - 解包 Result 结构，code !== 200 时抛错
 * @param {string} url    请求路径，如 /admin/plugin/list
 * @param {object} options fetch 配置
 * @returns {Promise<any>} 解包后的 data
 */
export async function request(url, options = {}) {
  const headers = { 'Content-Type': 'application/json' }
  const token = getAdminToken()
  if (token) headers['X-Admin-Token'] = token
  const { timeout = DEFAULT_TIMEOUT, signal: callerSignal, ...fetchOptions } = options
  const controller = new AbortController()
  let timedOut = false
  const timeoutId = setTimeout(() => {
    timedOut = true
    controller.abort()
  }, timeout)
  const forwardAbort = () => controller.abort()
  if (callerSignal) {
    if (callerSignal.aborted) controller.abort()
    else callerSignal.addEventListener('abort', forwardAbort, { once: true })
  }

  let resp
  try {
    resp = await fetch(`${BASE}${url}`, {
      ...fetchOptions,
      headers: { ...headers, ...(fetchOptions.headers || {}) },
      signal: controller.signal,
    })
  } catch (error) {
    if (timedOut) {
      const timeoutError = new Error('请求超时，请检查后端是否已启动后重试')
      timeoutError.code = 'TIMEOUT'
      throw timeoutError
    }
    if (error?.name === 'AbortError') throw error
    const networkError = new Error('无法连接管理服务，请确认后端已启动且网络正常')
    networkError.cause = error
    throw networkError
  } finally {
    clearTimeout(timeoutId)
    callerSignal?.removeEventListener('abort', forwardAbort)
  }

  let body = null
  const text = await resp.text()
  if (text) {
    try {
      body = JSON.parse(text)
    } catch {
      const invalidResponse = new Error('管理服务返回了无法解析的响应')
      invalidResponse.status = resp.status
      throw invalidResponse
    }
  }

  if (!resp.ok) {
    let message = `请求失败 HTTP ${resp.status}`
    if (body?.message) message = body.message
    const error = new Error(resp.status === 401 ? '管理令牌缺失或无效，请在左侧填写管理令牌' : message)
    error.status = resp.status
    if (resp.status === 401) window.dispatchEvent(new CustomEvent('yuni:unauthorized'))
    throw error
  }

  if (!body || typeof body !== 'object') {
    throw new Error('管理服务返回了空响应')
  }
  if (body.code !== 200) {
    const error = new Error(body.message || '请求失败')
    error.code = body.code
    if (body.code === 401) window.dispatchEvent(new CustomEvent('yuni:unauthorized'))
    throw error
  }

  return body.data
}
