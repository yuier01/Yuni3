import { describe, expect, it } from 'vitest'
import { adapterConfigFromForm, adapterFormFromConfig, createEmptyAdapterForm, validateAdapterForm } from './adapterConfig'

describe('adapter config helpers', () => {
  it('builds a WS configuration with direct token and numeric defaults', () => {
    const form = { ...createEmptyAdapterForm(), url: 'ws://192.168.0.103:13001', authMode: 'token', token: 'secret' }
    expect(adapterConfigFromForm(form)).toEqual({
      mode: 'ws',
      url: 'ws://192.168.0.103:13001',
      heartbeat_interval: 30000,
      timeout: 10000,
      reconnect_wait_seconds: 10,
      token: 'secret',
    })
  })

  it('builds HTTP config without WS-only options and maps env references', () => {
    const form = {
      ...createEmptyAdapterForm(), transport: 'http', url: 'http://127.0.0.1:3000', authMode: 'env', tokenEnv: 'ONEBOT_TOKEN',
    }
    expect(adapterConfigFromForm(form)).toEqual({
      mode: 'http', url: 'http://127.0.0.1:3000', token_ref: 'env:ONEBOT_TOKEN',
    })
  })

  it.each([
    [{ ...createEmptyAdapterForm(), url: '' }, '连接地址不能为空'],
    [{ ...createEmptyAdapterForm(), url: 'http://x' }, 'WebSocket 地址'],
    [{ ...createEmptyAdapterForm(), transport: 'http', url: 'ws://x' }, 'HTTP 地址'],
    [{ ...createEmptyAdapterForm(), url: 'ws://x', authMode: 'token' }, '请填写访问令牌'],
    [{ ...createEmptyAdapterForm(), url: 'ws://x', authMode: 'env', tokenEnv: '1 BAD' }, '环境变量名'],
    [{ ...createEmptyAdapterForm(), url: 'ws://x', heartbeatInterval: 0 }, '心跳间隔'],
  ])('rejects invalid form values', (form, expected) => {
    expect(() => validateAdapterForm(form)).toThrow(expected)
  })

  it('round-trips advanced JSON without losing known fields', () => {
    const jsonConfig = {
      mode: 'ws', url: 'ws://127.0.0.1:3001', token_ref: 'env:ONEBOT_TOKEN',
      heartbeat_interval: 15000, timeout: 5000, reconnect_wait_seconds: 3,
    }
    const form = adapterFormFromConfig(jsonConfig)
    expect(form).toMatchObject({ transport: 'ws', authMode: 'env', tokenEnv: 'ONEBOT_TOKEN', heartbeatInterval: 15000 })
    expect(adapterConfigFromForm(form)).toEqual(jsonConfig)
  })

  it('refuses to silently drop advanced-only keys', () => {
    expect(() => adapterFormFromConfig({ mode: 'ws', url: 'ws://x', custom_header: 'value' })).toThrow('表单不支持这些字段')
  })
})
