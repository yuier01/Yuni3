export const ADAPTER_DEFAULTS = {
  heartbeatInterval: 30000,
  timeout: 10000,
  reconnectWaitSeconds: 10,
}

export function createEmptyAdapterForm() {
  return {
    transport: 'ws',
    url: '',
    authMode: 'none',
    token: '',
    tokenEnv: '',
    ...ADAPTER_DEFAULTS,
  }
}

function positiveInteger(value, label) {
  const number = Number(value)
  if (!Number.isInteger(number) || number <= 0) throw new Error(`${label}必须是正整数`)
  return number
}

export function validateAdapterForm(form) {
  const url = String(form.url || '').trim()
  if (!url) throw new Error('连接地址不能为空')
  let parsed
  try {
    parsed = new URL(url)
  } catch {
    throw new Error('连接地址格式无效')
  }
  if (form.transport === 'ws') {
    if (!['ws:', 'wss:'].includes(parsed.protocol)) throw new Error('WebSocket 地址必须以 ws:// 或 wss:// 开头')
    positiveInteger(form.heartbeatInterval, '心跳间隔')
    positiveInteger(form.timeout, '请求超时')
    positiveInteger(form.reconnectWaitSeconds, '重连等待时间')
  } else if (form.transport === 'http') {
    if (!['http:', 'https:'].includes(parsed.protocol)) throw new Error('HTTP 地址必须以 http:// 或 https:// 开头')
  } else {
    throw new Error('不支持的通信模式')
  }
  if (form.authMode === 'token' && !String(form.token || '').trim()) throw new Error('请填写访问令牌，或改用环境变量引用')
  if (form.authMode === 'env') {
    const variable = String(form.tokenEnv || '').trim()
    if (!/^[A-Za-z_][A-Za-z0-9_]*$/.test(variable)) {
      throw new Error('环境变量名只能包含字母、数字和下划线，且不能以数字开头')
    }
  }
}

export function adapterConfigFromForm(form, { validate = true } = {}) {
  if (validate) validateAdapterForm(form)
  const mode = form.transport === 'http' ? 'http' : 'ws'
  const configuration = { mode, url: String(form.url || '').trim() }
  if (mode === 'ws') {
    configuration.heartbeat_interval = Number(form.heartbeatInterval) || ADAPTER_DEFAULTS.heartbeatInterval
    configuration.timeout = Number(form.timeout) || ADAPTER_DEFAULTS.timeout
    configuration.reconnect_wait_seconds = Number(form.reconnectWaitSeconds) || ADAPTER_DEFAULTS.reconnectWaitSeconds
  }
  if (form.authMode === 'token' && String(form.token || '').trim()) {
    configuration.token = String(form.token).trim()
  } else if (form.authMode === 'env' && String(form.tokenEnv || '').trim()) {
    configuration.token_ref = `env:${String(form.tokenEnv).trim()}`
  }
  return configuration
}

const WS_KEYS = new Set(['mode', 'url', 'token', 'token_ref', 'heartbeat_interval', 'timeout', 'reconnect_wait_seconds'])
const HTTP_KEYS = new Set(['mode', 'url', 'token', 'token_ref'])

export function adapterFormFromConfig(configuration) {
  if (!configuration || Array.isArray(configuration) || typeof configuration !== 'object') {
    throw new Error('配置必须是 JSON 对象')
  }
  const url = typeof configuration.url === 'string' ? configuration.url : ''
  const declaredMode = configuration.mode === undefined ? '' : String(configuration.mode).toLowerCase()
  const transport = declaredMode || (/^https?:\/\//.test(url) ? 'http' : 'ws')
  if (!['ws', 'http'].includes(transport)) throw new Error('mode 只支持 ws 或 http')
  const allowed = transport === 'ws' ? WS_KEYS : HTTP_KEYS
  const unknown = Object.keys(configuration).filter(key => !allowed.has(key))
  if (unknown.length) throw new Error(`表单不支持这些字段：${unknown.join('、')}，请留在高级 JSON 模式`)

  const hasToken = configuration.token !== undefined && configuration.token !== null && String(configuration.token).trim() !== ''
  const tokenRef = configuration.token_ref === undefined || configuration.token_ref === null ? '' : String(configuration.token_ref).trim()
  if (hasToken && tokenRef) throw new Error('token 与 token_ref 不能同时配置')
  let authMode = 'none'
  let tokenEnv = ''
  if (hasToken) authMode = 'token'
  else if (tokenRef) {
    if (!tokenRef.startsWith('env:') || tokenRef.length === 4) {
      throw new Error('表单只支持 env:环境变量名 形式的 token_ref，请留在高级 JSON 模式')
    }
    authMode = 'env'
    tokenEnv = tokenRef.slice(4)
  }

  return {
    transport,
    url,
    authMode,
    token: hasToken ? String(configuration.token).trim() : '',
    tokenEnv,
    heartbeatInterval: transport === 'ws' && configuration.heartbeat_interval != null
      ? configuration.heartbeat_interval
      : ADAPTER_DEFAULTS.heartbeatInterval,
    timeout: transport === 'ws' && configuration.timeout != null ? configuration.timeout : ADAPTER_DEFAULTS.timeout,
    reconnectWaitSeconds: transport === 'ws' && configuration.reconnect_wait_seconds != null
      ? configuration.reconnect_wait_seconds
      : ADAPTER_DEFAULTS.reconnectWaitSeconds,
  }
}
