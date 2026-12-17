// nexxo-fp: fe2940e5
import { expect, test, type Page } from '@playwright/test'
import { SHOP_URL } from '../playwright.config'
import { DEMO_PASSWORD, SELLER, getWallet } from '../support/api'
import { submitAuthForm } from '../support/ui'
import { expectBalance, fund, newSignedInUser, newUserElsewhere, openAs } from '../support/wallet'

// Use cases 7 (shop checkout → "Pay with Wallet" → shop shows paid) and 8 (the seller sees the income).
// "Pay with Wallet" is OAuth: the shop pushes the payment to the wallet (PAR), the customer signs in at the wallet if
// needed and approves on the wallet's consent page, the shop redeems the code with its PKCE verifier and charges.
// The seeded cart of "Gadget Hub" (owned by seller@demo.local) totals $98.00.

async function startCheckout(page: Page) {
  await page.goto(`${SHOP_URL}/`) // the shop's own site
  await expect(page.getByRole('heading', { name: /Gadget Hub/ })).toBeVisible()
  await expect(page.getByRole('row', { name: /Order total/ })).toContainText('$98.00')
  await page.getByRole('button', { name: 'Pay with Wallet' }).click()
}

async function approveOnConsentPage(page: Page) {
  await expect(page).toHaveURL(/\/wallet\/consent\?req=/)
  await expect(page.getByRole('heading', { name: 'Gadget Hub asks to charge your wallet' })).toBeVisible()
  await expect(page.getByText('$98.00').first()).toBeVisible()
  await page.getByRole('button', { name: 'Approve $98.00' }).click()
  await expect(page).toHaveURL(new RegExp(`^${SHOP_URL}/return\\?`))
  await expect(page.getByRole('heading', { name: 'Order paid ✓' })).toBeVisible()
  await expect(page.getByText(/total \$98\.00/)).toBeVisible()
}

test.describe('UC7 + UC8 shop checkout', () => {
  test('a funded user pays the shop with the wallet; the seller sees the income', async ({ page, browser }) => {
    const buyer = await newSignedInUser(page, 'buyer')
    await fund(page, '120.00', 12000)

    const seller = await openAs(browser, SELLER, DEMO_PASSWORD)
    const sellerBefore = (await getWallet(seller.page.request)).balanceMinor

    await test.step('UC7 checkout: shop → wallet consent (already signed in) → Approve → shop shows "Order paid"', async () => {
      await startCheckout(page)
      // The browser carries only the pushed request's reference, never the amount.
      await approveOnConsentPage(page)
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

  test('a shopper not signed in at the wallet signs in there, then approves', async ({ page, browser }) => {
    // The account and its money exist already (made in another browser); this browser has no wallet cookies.
    const owner = await newUserElsewhere(browser, 'shopper')
    await fund(owner.page, '100.00', 10000)
    await owner.context.close()

    await startCheckout(page)
    await expect(page).toHaveURL(/\/wallet\/signin\?req=/) // the wallet's sign-in page, for this payment request
    await page.getByLabel('Email').fill(owner.user.email)
    await page.getByLabel('Password').fill(owner.user.password)
    await submitAuthForm(page, 'Sign in')
    await approveOnConsentPage(page)
  })

  test('declining on the wallet takes no money', async ({ page }) => {
    await newSignedInUser(page, 'decliner')
    await fund(page, '100.00', 10000)
    await startCheckout(page)
    await expect(page).toHaveURL(/\/wallet\/consent\?req=/)
    await page.getByRole('button', { name: 'Cancel' }).click()
    await expect(page).toHaveURL(new RegExp(`^${SHOP_URL}/return\\?error=access_denied`))
    await expect(page.getByRole('heading', { name: 'Payment cancelled' })).toBeVisible()
    await expectBalance(page, 10000)
  })
})
