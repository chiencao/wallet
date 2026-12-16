// nexxo-fp: b6d45c37
import { expect, test } from '@playwright/test'
import { randomUUID } from 'node:crypto'
import { ADMIN, DEMO_PASSWORD, apiSignInOk, newApiContext, post } from '../support/api'
import { newSignedInUser } from '../support/wallet'

// Use case 10: RBAC. The SPA hides what a role cannot use; the API enforces it (docs/design.md §3).

test.describe('UC10 RBAC', () => {
  test('a USER opening /wallet/admin is sent back to the user dashboard', async ({ page }) => {
    const user = await newSignedInUser(page, 'rbac')
    await page.goto('/wallet/admin')
    await expect(page).toHaveURL(/\/wallet\/?$/)
    await expect(page.getByRole('heading', { name: `Hi, ${user.displayName}` })).toBeVisible()
    await expect(page.getByRole('heading', { name: 'Reconciliation' })).toHaveCount(0)
  })

  test('a USER calling the admin API gets 403', async ({ page }) => {
    await newSignedInUser(page, 'rbac-api')
    expect((await page.request.get('/api/admin/reconciliation/summary')).status()).toBe(403)
    const run = await post(page.request, '/api/admin/reconciliation/runs', { businessDate: '2026-01-01' })
    expect(run.status()).toBe(403)
  })

  test('an anonymous caller gets 401 on the wallet API', async ({ baseURL }) => {
    const anonymous = await newApiContext(baseURL!)
    expect((await anonymous.get('/api/wallet')).status()).toBe(401)
    expect((await anonymous.get('/api/admin/reconciliation/summary')).status()).toBe(401)
    await anonymous.dispose()
  })

  test('an ADMIN cannot use the money-moving user API (separation of duties)', async ({ baseURL }) => {
    const admin = await newApiContext(baseURL!)
    await apiSignInOk(admin, ADMIN, DEMO_PASSWORD)
    expect((await admin.get('/api/admin/reconciliation/summary')).status()).toBe(200)
    expect((await admin.get('/api/wallet')).status()).toBe(403)
    const transfer = await post(admin, '/api/transfers', { recipientEmail: 'bob@demo.local', amountMinor: 100 }, {
      'Idempotency-Key': randomUUID(),
    })
    expect(transfer.status()).toBe(403)
    await admin.dispose()
  })
})
