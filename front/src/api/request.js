const BASE = ''
const TOKEN_KEY = 'yuni.admin.token'

export function getAdminToken() {
  return localStorage.getItem(TOKEN_KEY) || ''
}

export function setAdminToken(token) {
  const value = (token || '').trim()
  if (value) localStorage.setItem(TOKEN_KEY, value)
  else localStorage.removeItem(TOKEN_KEY)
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
  const resp = await fetch(`${BASE}${url}`, {
    ...options,
    headers: { ...headers, ...(options.headers || {}) },
  })

  if (!resp.ok) {
    let message = `请求失败 HTTP ${resp.status}`
    try {
      const body = await resp.json()
      if (body?.message) message = body.message
    } catch {
      // 非 JSON 错误响应保留 HTTP 状态信息
    }
    const error = new Error(resp.status === 401 ? '管理令牌缺失或无效，请在左侧填写管理令牌' : message)
    error.status = resp.status
    throw error
  }

  const json = await resp.json()
  if (json.code !== 200) {
    throw new Error(json.message || '请求失败')
  }

  return json.data
}
