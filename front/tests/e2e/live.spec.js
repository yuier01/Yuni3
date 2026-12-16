import { expect, test } from '@playwright/test'

/**
 * Opt-in end-to-end checks against a running Yuni backend. They are skipped
 * automatically when the admin API is unavailable, so the regular mocked UI
 * suite remains self-contained.
 */
test.describe('live admin integration', () => {
  test('dashboard, plugins and group chat work with the running backend', async ({ page, request }) => {
    test.setTimeout(45000)
    const health = await request.post('/admin/dashboard/bot-status', { data: {} }).catch(() => null)
    test.skip(!health?.ok(), 'Yuni backend is not running behind the Vite proxy')

    const pageErrors = []
    // The UI always requires a gate token. Backends without admin auth accept
    // any non-empty value; authenticated backends make the health check above
    // fail and skip this opt-in live test unless a matching token is provided.
    await page.addInitScript(() => localStorage.setItem('yuni.admin.token', 'live-e2e-token'))
    page.on('pageerror', error => pageErrors.push(error.message))
    page.on('console', message => {
      if (message.type() === 'error') pageErrors.push(message.text())
    })

    await page.goto('/')
    await expect(page.getByRole('heading', { name: /今日概览/ })).toBeVisible()
    await expect(page.getByRole('heading', { name: /Bot 状态/ })).toBeVisible()
    await expect(page.getByText('接入群组')).toBeVisible()
    await expect(page.locator('aside').getByText('Bot 在线').last()).toBeVisible()

    await page.goto('/plugins/installed')
    await expect(page.getByRole('heading', { name: '插件管理' })).toBeVisible()
    await expect(page.getByText('个模块 ·')).toBeVisible()
    const detailButtons = page.getByRole('button', { name: /查看 .* 详情/ })
    expect(await detailButtons.count()).toBeGreaterThan(0)
    await detailButtons.first().click()
    await expect(page.getByRole('dialog', { name: /./ })).toBeVisible()
    await page.keyboard.press('Escape')
    await expect(page.getByRole('dialog', { name: /./ })).toBeHidden()

    const groupsResponse = await request.post('/admin/groups/list', { data: {} })
    const groups = (await groupsResponse.json()).data || []
    test.skip(!groups.length, 'No online OneBot group is available')

    await page.goto('/groups')
    const firstGroup = groups[0]
    const groupButton = page.getByRole('button', { name: new RegExp(firstGroup.group_name) }).first()
    await expect(groupButton).toBeVisible()
    await groupButton.click()
    await expect(page.getByText('实时消息已连接')).toBeVisible()
    await expect(page.getByRole('heading', { name: firstGroup.group_name })).toBeVisible()

    const messagesResponse = await request.post('/admin/groups/messages', {
      data: { group_id: firstGroup.group_id, page: 1, size: 50 },
    })
    const messages = (await messagesResponse.json()).data?.messages || []
    if (messages.length) {
      expect(messages[0]).toHaveProperty('message_id')
      const newestText = messages[0].message
      if (newestText) await expect(page.getByText(newestText, { exact: true }).last()).toBeVisible()
    }

    expect(pageErrors).toEqual([])
  })
})
