import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import Adapters from './Adapters.vue'

const api = vi.hoisted(() => ({
  getAdapterList: vi.fn(),
  getAdapterArtifacts: vi.fn(),
  addAdapter: vi.fn(),
  updateAdapter: vi.fn(),
  deleteAdapter: vi.fn(),
  startAdapter: vi.fn(),
  stopAdapter: vi.fn(),
  installAdapterArtifact: vi.fn(),
  activateAdapterArtifact: vi.fn(),
  uninstallAdapterArtifact: vi.fn(),
}))

vi.mock('../api/adapter', () => api)

const activeInstance = {
  instance_id: 'onebot-default',
  protocol_type: 'onebot',
  bot_key: { platform: 'onebot', bot_id: '2775446955' },
  state: 'ACTIVE',
  enabled: true,
  revision: 1,
  generation_id: { value: 1 },
  pending_events: 0,
  rejected_events: 0,
  duplicate_events: 0,
  last_error: null,
}

const artifacts = [
  {
    id: 'onebot-adapter', version: '0.1.1', protocol_type: 'onebot', digest: 'new-digest',
    active: true, size: 97591, provider_class: 'example.Provider',
  },
  {
    id: 'onebot-adapter', version: '0.1.0', protocol_type: 'onebot', digest: 'old-digest',
    active: false, size: 95977, provider_class: 'example.Provider',
  },
]

beforeEach(() => {
  for (const fn of Object.values(api)) fn.mockReset()
  api.getAdapterList.mockResolvedValue([activeInstance])
  api.getAdapterArtifacts.mockResolvedValue(artifacts.map(item => ({ ...item })))
})

afterEach(() => {
  vi.restoreAllMocks()
})

describe('Adapters', () => {
  it('keeps the active artifact uninstall disabled and only allows unloading the inactive one', async () => {
    vi.spyOn(window, 'confirm').mockReturnValue(true)
    api.uninstallAdapterArtifact.mockResolvedValue(null)
    const wrapper = mount(Adapters)
    await flushPromises()

    const uninstallButtons = wrapper.findAll('button').filter(button => button.text() === '卸载')
    expect(uninstallButtons).toHaveLength(2)
    expect(uninstallButtons[0].attributes('disabled')).toBeDefined()
    expect(uninstallButtons[1].attributes('disabled')).toBeUndefined()

    await uninstallButtons[1].trigger('click')
    await flushPromises()

    expect(api.uninstallAdapterArtifact).toHaveBeenCalledWith('old-digest')
    expect(wrapper.find('[role="alert"]').text()).toContain('适配器制品已卸载')
    wrapper.unmount()
  })

  it('shows a prominent fixed alert when unloading is rejected', async () => {
    const message = '该适配器制品仍被运行中的实例使用，请先停止或更新相关实例'
    vi.spyOn(window, 'confirm').mockReturnValue(true)
    api.uninstallAdapterArtifact.mockRejectedValue(new Error(message))
    const wrapper = mount(Adapters)
    await flushPromises()

    const inactiveButton = wrapper.findAll('button').filter(button => button.text() === '卸载')[1]
    await inactiveButton.trigger('click')
    await flushPromises()

    const alert = wrapper.find('[role="alert"]')
    expect(alert.exists()).toBe(true)
    expect(alert.text()).toContain(message)
    expect(alert.classes()).toContain('fixed')
    expect(alert.classes()).toContain('border-rose-400')
    expect(alert.classes()).toContain('z-[80]')
    expect(wrapper.find('button[aria-label="关闭提示"]').exists()).toBe(true)
    wrapper.unmount()
  })
})
