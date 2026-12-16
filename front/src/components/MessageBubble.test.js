import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import MessageBubble from './MessageBubble.vue'

function mountBubble(segments, extra = {}) {
  return mount(MessageBubble, {
    props: { plainText: false, message: '', segments, ...extra },
  })
}

describe('MessageBubble', () => {
  it('falls back to the thumbnail and then to a readable retry placeholder', async () => {
    const wrapper = mountBubble([{
      type: 'image',
      data: {
        url: 'https://example.test/primary.jpg',
        thumb: 'https://example.test/thumb.jpg',
        summary: '[图片]',
      },
    }])

    expect(wrapper.find('img').attributes('src')).toBe('https://example.test/primary.jpg')
    await wrapper.find('img').trigger('error')
    expect(wrapper.find('img').attributes('src')).toBe('https://example.test/thumb.jpg')
    await wrapper.find('img').trigger('error')

    expect(wrapper.find('img').exists()).toBe(false)
    expect(wrapper.text()).toContain('[图片]')
    expect(wrapper.text()).toContain('重新加载')
    await wrapper.find('button').trigger('click')
    expect(wrapper.emitted('refresh')).toHaveLength(1)
  })

  it('recovers an image from a legacy CQ raw message and emits a preview click', async () => {
    const wrapper = mountBubble([], {
      message: '[CQ:image,file=legacy.jpg,url=https://example.test/legacy.jpg?x=1&amp;rkey=fresh]',
    })

    const image = wrapper.find('img')
    expect(image.exists()).toBe(true)
    expect(image.attributes('src')).toBe('https://example.test/legacy.jpg?x=1&rkey=fresh')
    await image.trigger('click')
    expect(wrapper.emitted('imgClick')[0]).toEqual(['https://example.test/legacy.jpg?x=1&rkey=fresh'])
  })

  it('renders market faces as images when a URL exists, otherwise as a label', () => {
    const withImage = mountBubble([{ type: 'mface', data: { url: 'https://example.test/emoji.gif' } }])
    expect(withImage.find('img').attributes('src')).toBe('https://example.test/emoji.gif')

    const withoutImage = mountBubble([{ type: 'mface', data: { summary: '[商城表情]' } }])
    expect(withoutImage.find('img').exists()).toBe(false)
    expect(withoutImage.text()).toContain('[商城表情]')
  })

  it('falls back to a face label when the emoji CDN image fails', async () => {
    const wrapper = mountBubble([{ type: 'face', data: { id: '13' } }])
    expect(wrapper.find('img').attributes('src')).toContain('/13/apng/13.png')
    await wrapper.find('img').trigger('error')
    expect(wrapper.find('img').exists()).toBe(false)
    expect(wrapper.text()).toContain('[表情#13]')
  })

  it('renders JSON cards with a safe clickable title and description', () => {
    const payload = {
      prompt: '[QQ小程序] 示例卡片',
      meta: { detail_1: { title: '示例标题', desc: '示例摘要', qqdocurl: 'https://example.test/card' } },
    }
    const wrapper = mountBubble([{ type: 'json', data: { data: JSON.stringify(payload) } }])

    const link = wrapper.find('a')
    expect(link.exists()).toBe(true)
    expect(link.attributes('href')).toBe('https://example.test/card')
    expect(link.text()).toContain('[QQ小程序] 示例卡片')
    expect(link.text()).toContain('示例摘要')
  })

  it('renders playable media and file downloads only when safe URLs exist', () => {
    const wrapper = mountBubble([
      { type: 'video', data: { url: 'https://example.test/v.mp4', thumb: 'https://example.test/v.jpg' } },
      { type: 'record', data: { url: 'https://example.test/a.amr' } },
      { type: 'file', data: { name: 'demo.zip', file_size: '2048', url: 'https://example.test/demo.zip' } },
      { type: 'at', data: { qq: 'all' } },
      { type: 'text', data: { text: ' 你好' } },
    ])

    expect(wrapper.find('video').attributes('src')).toBe('https://example.test/v.mp4')
    expect(wrapper.find('video').attributes('poster')).toBe('https://example.test/v.jpg')
    expect(wrapper.find('audio').attributes('src')).toBe('https://example.test/a.amr')
    expect(wrapper.find('a').attributes('href')).toBe('https://example.test/demo.zip')
    expect(wrapper.text()).toContain('[文件: demo.zip 2K]')
    expect(wrapper.text()).toContain('@全体成员')
    expect(wrapper.text()).toContain(' 你好')
  })
})
