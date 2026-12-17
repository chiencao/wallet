// nexxo-fp: fc0b5b1b
import { expect, test } from '@playwright/test'
import { BANK_URL, SHOP_URL } from '../playwright.config'

// The bank's "Signed in as" and the shop's "Shopping as" dropdowns: each system's own demo customers instead of a
// login. The choice is remembered (cookie) and changes the saved data shown; paying still signs in at the wallet.

test.describe('demo customer pickers (bank and shop)', () => {
  test('bank: choosing Alice fills in her saved wallet account', async ({ page }) => {
    await page.goto(`${BANK_URL}/`)
    await expect(page.getByLabel('Signed in as')).toHaveValue('')
    await page.getByLabel('Signed in as').selectOption({ label: 'Alice Nguyen' })
    await page.getByRole('button', { name: 'Switch' }).click()
    await expect(page.getByLabel('Signed in as')).toHaveValue('1')
    await expect(page.getByLabel('Virtual account')).toHaveValue('9704000000000001')
    await expect(page.getByRole('heading', { name: 'Your last transfers' })).toBeVisible()
  })

  test('shop: choosing a shopper shows that shopper\'s orders', async ({ page }) => {
    await page.goto(`${SHOP_URL}/`)
    await expect(page.getByRole('heading', { name: 'Recent guest orders' })).toBeVisible()
    await page.getByLabel('Shopping as').selectOption({ label: 'Bob Smith' })
    await page.getByRole('button', { name: 'Switch' }).click()
    await expect(page.getByLabel('Shopping as')).toHaveValue('2')
    await expect(page.getByRole('heading', { name: 'Your recent orders' })).toBeVisible()
  })

  test('shopping as Bob pre-fills his email on the wallet sign-in (login_hint), any account can still sign in', async ({ page }) => {
    await page.goto(`${SHOP_URL}/`)
    await page.getByLabel('Shopping as').selectOption({ label: 'Bob Smith' })
    await page.getByRole('button', { name: 'Switch' }).click()
    await page.getByRole('button', { name: 'Pay with Wallet' }).click()
    await expect(page).toHaveURL(/\/wallet\/signin\?req=/)
    await expect(page.getByLabel('Email')).toHaveValue('bob@demo.local')
    await expect(page.getByLabel('Email')).toBeEditable()
  })
})
