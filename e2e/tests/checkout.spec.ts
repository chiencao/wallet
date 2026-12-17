// nexxo-fp: fe2940e5
import { expect, test } from '@playwright/test'
import { SHOP_URL } from '../playwright.config'
import { DEMO_PASSWORD, SELLER, getWallet } from '../support/api'
import { expectBalance, fund, newSignedInUser, openAs } from '../support/wallet'

// Use cases 7 (shop checkout → wallet pay page → shop shows paid) and 8 (the seller sees the income).
// The seeded cart of "Gadget Hub" (owned by seller@demo.local) totals $98.00.

test.describe('UC7 + UC8 shop checkout', () => {
  test('a funded user pays the shop with the wallet; the seller sees the income', async ({ page, browser }) => {
    const buyer = await newSignedInUser(page, 'buyer')
    await fund(page, '120.00', 12000)

    const seller = await openAs(browser, SELLER, DEMO_PASSWORD)
    const sellerBefore = (await getWallet(seller.page.request)).balanceMinor

    await test.step('UC7 checkout: shop → wallet pay page → Pay → shop shows "Order paid"', async () => {
      await page.goto(`${SHOP_URL}/`) // the shop's own site
      await expect(page.getByRole('heading', { name: /Gadget Hub/ })).toBeVisible()
      await expect(page.getByRole('row', { name: /Order total/ })).toContainText('$98.00')
      await page.getByRole('button', { name: 'Pay with Wallet' }).click()

      // The shop created a payment intent through the merchant API and redirected to the wallet's hosted pay page.
      await expect(page).toHaveURL(/\/wallet\/pay\/[^/]+$/)
      await expect(page.getByRole('heading', { name: 'Gadget Hub' })).toBeVisible()
      await expect(page.getByText('Awaiting payment')).toBeVisible()
      await page.getByRole('button', { name: 'Pay $98.00' }).click()

      await expect(page).toHaveURL(new RegExp(`^${SHOP_URL}/return`))
      await expect(page.getByRole('heading', { name: 'Order paid ✓' })).toBeVisible()
      await expect(page.getByText(/total \$98\.00/)).toBeVisible()
      await expectBalance(page, 12000 - 9800)
      await expect(page.getByRole('main').getByRole('listitem').filter({ hasText: 'To Gadget Hub' })).toContainText('$98.00')
    })

    await test.step('UC8 the seller sees the payment in activity', async () => {
      await seller.page.goto('/wallet/activity')
      const income = seller.page.getByRole('main').getByRole('listitem').filter({ hasText: `From ${buyer.displayName}` })
      await expect(income).toHaveCount(1)
      await expect(income).toContainText('$98.00')
      await expect(income).toContainText('Payment')
      expect((await getWallet(seller.page.request)).balanceMinor).toBe(sellerBefore + 9800)
    })
    await seller.context.close()
  })
})
