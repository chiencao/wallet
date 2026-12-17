// nexxo-fp: 5edcebfc
import { expect, type Browser, type BrowserContext, type Locator, type Page } from '@playwright/test'
import { BANK_URL } from '../playwright.config'
import { apiSignInOk, apiSignUp, uniqueUser, type User } from './api'

/** "$1,234.50" for 123450 cents (same format as the SPA). */
export function usd(minor: number): string {
  const dollars = Math.trunc(Math.abs(minor) / 100).toLocaleString('en-US')
  return `${minor < 0 ? '-' : ''}$${dollars}.${String(Math.abs(minor) % 100).padStart(2, '0')}`
}

/** The balance card on the dashboard (a region named "Available balance"). */
export function balanceCard(page: Page): Locator {
  return page.getByRole('region', { name: 'Available balance' })
}

/** Reloads the dashboard until the balance shows `minor` (deposits arrive by webhook, asynchronously). */
export async function expectBalance(page: Page, minor: number): Promise<void> {
  await expect(async () => {
    await page.goto('/wallet/')
    await expect(balanceCard(page).getByText(usd(minor), { exact: true })).toBeVisible({ timeout: 3_000 })
  }).toPass({ timeout: 45_000, intervals: [500, 1_000, 2_000] })
}

/** Creates a fresh user via the API in this page's context and opens the dashboard, signed in. */
export async function newSignedInUser(page: Page, label: string): Promise<User> {
  const user = uniqueUser(label)
  await apiSignUp(page.request, user)
  await page.goto('/wallet/')
  await expect(page.getByRole('heading', { name: `Hi, ${user.displayName}` })).toBeVisible()
  return user
}

/** A second browser context (another person) signed in as `email`, on its dashboard. */
export async function openAs(browser: Browser, email: string, password: string): Promise<{ context: BrowserContext; page: Page }> {
  const context = await browser.newContext()
  const page = await context.newPage()
  await apiSignInOk(page.request, email, password)
  return { context, page }
}

/** A fresh user in its own browser context (another person, e.g. a recipient), signed in, on its dashboard. */
export async function newUserElsewhere(browser: Browser, label: string): Promise<{ user: User; context: BrowserContext; page: Page }> {
  const context = await browser.newContext()
  const page = await context.newPage()
  const user = await newSignedInUser(page, label)
  return { user, context, page }
}

/**
 * Bank top-up as a customer would do it: dashboard "Top up at bank" opens the bank's own site (another origin),
 * pre-filled with ?va=; then
 * amount, optional simulated problem, "Top up". Returns the bank reference (BNK-...).
 */
export async function topUpAtBank(page: Page, amount: string, problem?: "Don't send webhook" | 'Send webhook twice'): Promise<string> {
  await page.goto('/wallet/')
  await page.getByRole('link', { name: 'Top up at bank' }).click()
  await expect(page).toHaveURL(new RegExp(`^${BANK_URL}/\\?va=\\d+`))
  const va = new URL(page.url()).searchParams.get('va')!
  await expect(page.getByLabel('Virtual account')).toHaveValue(va)
  await page.getByLabel('Amount (USD)').fill(amount)
  if (problem) {
    await page.getByText('Simulate problems').click()
    await page.getByLabel(problem).check()
  }
  await page.getByRole('button', { name: 'Top up', exact: true }).click()
  await expect(page.getByText(/Transfer BNK-\S+ created/)).toBeVisible()
  const reference = new URL(page.url()).searchParams.get('created')
  expect(reference).toMatch(/^BNK-/)
  return reference!
}

/** Funds the signed-in user through the bank page and waits until the wallet shows the new balance. */
export async function fund(page: Page, amount: string, expectedBalanceMinor: number): Promise<void> {
  await topUpAtBank(page, amount)
  await expectBalance(page, expectedBalanceMinor)
}

/** Send form up to the Review step (recipient lookup shows the name). */
export async function fillSendForm(page: Page, recipientEmail: string, amount: string, memo?: string, recipientName?: string) {
  await page.goto('/wallet/send')
  await page.getByLabel('Recipient email').fill(recipientEmail)
  if (recipientName) await expect(page.getByText(recipientName).first()).toBeVisible() // lookup hint
  await page.getByLabel('Amount (USD)').fill(amount)
  if (memo) await page.getByLabel('Memo (optional)').fill(memo)
  await page.getByRole('button', { name: 'Review' }).click()
}

export function confirmButton(page: Page): Locator {
  return page.getByRole('button', { name: /^Confirm and send/ })
}
